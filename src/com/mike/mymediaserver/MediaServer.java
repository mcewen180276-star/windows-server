package com.mike.mymediaserver;

import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.*;

final class MediaServer implements Closeable {
    static final String CD="urn:schemas-upnp-org:service:ContentDirectory:1", CM="urn:schemas-upnp-org:service:ConnectionManager:1", DEVICE="urn:schemas-upnp-org:device:MediaServer:1";
    static final String FEATURES="DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000";
    static final class Item {
        final String id,name,mime,uri,group,folder; final long size;
        Item(String id,String name,String mime,String uri,String group,String folder,long size){this.id=id;this.name=name;this.mime=mime;this.uri=uri;this.group=group;this.folder=folder;this.size=size;}
    }
    interface Source { InputStream open(Item item,long offset) throws IOException; default byte[] thumb(Item item) throws IOException { return null; } }
    static final class Device { volatile long seen; volatile String agent="", file=""; }
    final ConcurrentHashMap<String,Device> devices=new ConcurrentHashMap<>();
    volatile List<Item> items=Collections.emptyList(); volatile int update=1;
    final InetAddress address; final NetworkInterface iface; final int prefix; final String uuid; final Source source;
    final ThreadPoolExecutor pool=new ThreadPoolExecutor(0,24,45,TimeUnit.SECONDS,new SynchronousQueue<>());
    final Set<Socket> sockets=ConcurrentHashMap.newKeySet();
    String friendlyName="My Media Server"; final Map<String,byte[]> thumbs=Collections.synchronizedMap(new LinkedHashMap<String,byte[]>(64,.75f,true){ protected boolean removeEldestEntry(Map.Entry<String,byte[]> e){return size()>100;} }); volatile boolean running; volatile String discovery="Starting"; ServerSocket http; volatile DatagramChannel ssdp, announceSocket; volatile long discoveryReplies=0, announcements=0; volatile String discoveryDetail=""; String base;
    MediaServer(InetAddress addr,NetworkInterface iface,int prefix,String uuid,Source src){address=addr;this.iface=iface;this.prefix=prefix;this.uuid="uuid:"+uuid;source=src;}
    void setItems(List<Item> next){items=Collections.unmodifiableList(new ArrayList<>(next));thumbs.clear();update++;}
    void start() throws IOException {
        http=new ServerSocket(); http.setReuseAddress(true);
        try{http.bind(new InetSocketAddress(address,8192));}catch(IOException ex){http.close();http=new ServerSocket();http.bind(new InetSocketAddress(address,0));}
        base="http://"+address.getHostAddress()+":"+http.getLocalPort();
        running=true; new Thread(this::accept,"http").start();new Thread(this::discover,"ssdp").start();
    }
    boolean allowed(InetAddress peer){
        byte[] a=address.getAddress(), b=peer.getAddress(); if(a.length!=4||b.length!=4||prefix<1||prefix>32)return false;
        for(int i=0;i<prefix;i++)if(((a[i/8]^b[i/8])&(128>>(i%8)))!=0)return false;return true;
    }
    void accept(){while(running)try{Socket s=http.accept();if(!allowed(s.getInetAddress())){s.close();continue;}sockets.add(s);try{pool.execute(()->handle(s));}catch(RejectedExecutionException e){sockets.remove(s);s.close();}}catch(IOException e){if(running)discovery="HTTP listener error";}}
    String[] targets(){return new String[]{"upnp:rootdevice",uuid,DEVICE,CD,CM};}
    String usn(String target){return target.equals(uuid)?uuid:uuid+"::"+target;}
    // Explicit IPv4 sockets avoid the Windows dual-stack multicast interface problem.
    DatagramChannel openListener(InetAddress group,boolean wildcard)throws IOException{
        DatagramChannel c=DatagramChannel.open(StandardProtocolFamily.INET);
        try{c.setOption(StandardSocketOptions.SO_REUSEADDR,true);c.bind(new InetSocketAddress(wildcard?InetAddress.getByName("0.0.0.0"):address,1900));c.setOption(StandardSocketOptions.IP_MULTICAST_IF,iface);c.setOption(StandardSocketOptions.IP_MULTICAST_TTL,2);c.join(group,iface);c.configureBlocking(false);return c;}catch(Exception e){try{c.close();}catch(IOException ignored){}throw new IOException((wildcard?"Wildcard":"Adapter")+" listener: "+e.getMessage(),e);}
    }
    DatagramChannel openAnnouncer()throws IOException{
        DatagramChannel c=DatagramChannel.open(StandardProtocolFamily.INET);
        try{c.bind(new InetSocketAddress(address,0));c.setOption(StandardSocketOptions.IP_MULTICAST_IF,iface);c.setOption(StandardSocketOptions.IP_MULTICAST_TTL,2);return c;}catch(Exception e){try{c.close();}catch(IOException ignored){}throw new IOException("IPv4 announcement: "+e.getMessage(),e);}
    }
    void discover(){
        try{
            InetAddress group=InetAddress.getByName("239.255.255.250");
            DatagramChannel sender=openAnnouncer();announceSocket=sender;if(!running){sender.close();return;}
            long next=0,retry=0;
            ByteBuffer buf=ByteBuffer.allocate(8192);
            while(running){
                long now=System.currentTimeMillis();
                if(ssdp==null&&now>=retry){
                    retry=now+15000;
                    try{ssdp=openListener(group,true);discoveryDetail="Listening on UDP 1900 (IPv4)";}
                    catch(IOException first){try{ssdp=openListener(group,false);discoveryDetail="Listening on adapter UDP 1900";}catch(IOException second){discoveryDetail=first.getMessage()+"; "+second.getMessage();}}
                    if(!running){closeChannel(ssdp);break;}
                    discovery=ssdp==null?"DLNA announcing only — listener retrying":"DLNA advertising and listening";
                    next=0;
                }
                if(now>=next){
                    boolean sent=announce("ssdp:alive");
                    if(!sent)discovery="DLNA announcement failed — "+discoveryDetail;
                    next=now+(now-discoveryStart<20000?2500:15000);
                }
                DatagramChannel listener=ssdp;
                if(listener!=null){
                    try{
                        for(int i=0;i<32;i++){buf.clear();SocketAddress peer=listener.receive(buf);if(peer==null)break;InetSocketAddress remote=(InetSocketAddress)peer;if(!allowed(remote.getAddress()))continue;buf.flip();
                            String message=StandardCharsets.US_ASCII.decode(buf).toString();
                            for(String response:responses(message)){sender.send(ByteBuffer.wrap(response.getBytes(StandardCharsets.US_ASCII)),remote);discoveryReplies++;}
                        }
                    }catch(IOException e){discoveryDetail="Receive failed: "+e.getMessage();closeChannel(listener);ssdp=null;retry=0;}
                }
                try{Thread.sleep(100);}catch(InterruptedException e){Thread.currentThread().interrupt();break;}
            }
        }catch(Exception e){if(running){discoveryDetail=e.toString();discovery="DLNA unavailable — "+e.getMessage();}}
        finally{closeChannel(ssdp);closeChannel(announceSocket);}
    }
    final long discoveryStart=System.currentTimeMillis();
    static void closeChannel(DatagramChannel c){if(c!=null)try{c.close();}catch(IOException ignored){}}
    List<String> responses(String msg){
        List<String> results=new ArrayList<>();
        if(!msg.toUpperCase(Locale.ROOT).startsWith("M-SEARCH "))return results;
        Map<String,String> h=headers(msg);String st=h.getOrDefault("st","");if(!h.getOrDefault("man","").toLowerCase(Locale.ROOT).contains("ssdp:discover"))return results;
        for(String t:targets())if(st.equalsIgnoreCase("ssdp:all")||st.equalsIgnoreCase(t))
            results.add("HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=180\r\nDATE: "+date()+"\r\nEXT:\r\nLOCATION: "+base+"/device.xml\r\nSERVER: Windows/10 UPnP/1.0 MyMediaServer/1.1\r\nST: "+t+"\r\nUSN: "+usn(t)+"\r\n\r\n");
        return results;
    }
    synchronized boolean announce(String nts){
        DatagramChannel sender=announceSocket;if(sender==null||!sender.isOpen())return false;
        try{InetSocketAddress target=new InetSocketAddress("239.255.255.250",1900);
            for(String t:targets()){
                String v="NOTIFY * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nCACHE-CONTROL: max-age=180\r\nLOCATION: "+base+"/device.xml\r\nNT: "+t+"\r\nNTS: "+nts+"\r\nSERVER: Windows/10 UPnP/1.0 MyMediaServer/1.1\r\nUSN: "+usn(t)+"\r\n\r\n";
                sender.send(ByteBuffer.wrap(v.getBytes(StandardCharsets.US_ASCII)),target);announcements++;
            }return true;
        }catch(IOException e){discoveryDetail="Multicast send failed: "+e.getMessage();return false;}
    }
    static String date(){return java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC));}
    static Map<String,String> headers(String msg){Map<String,String> h=new HashMap<>();for(String l:msg.split("\r?\n")){int p=l.indexOf(':');if(p>0)h.put(l.substring(0,p).trim().toLowerCase(Locale.ROOT),l.substring(p+1).trim());}return h;}
    static String line(InputStream in,int max)throws IOException{ByteArrayOutputStream b=new ByteArrayOutputStream();for(int i=0;i<max;i++){int c=in.read();if(c<0){if(b.size()==0)return null;break;}if(c==10)return b.toString("ISO-8859-1").replace("\r","");b.write(c);}throw new IOException("long or incomplete line");}
    void handle(Socket s){try(Socket ignored=s){
        s.setSoTimeout(15000);InputStream in=new BufferedInputStream(s.getInputStream());OutputStream out=new BufferedOutputStream(s.getOutputStream());
        String request=line(in,4096);if(request==null)return;String[] p=request.split(" ");if(p.length!=3)return;
        String method=p[0],path=p[1];Map<String,String> h=new HashMap<>();int total=0;while(true){String l=line(in,8192);if(l==null)return;if(l.isEmpty())break;total+=l.length();if(total>32768)return;int c=l.indexOf(':');if(c>0)h.put(l.substring(0,c).trim().toLowerCase(Locale.ROOT),l.substring(c+1).trim());}
        if(path.startsWith("http://"))path=URI.create(path).getRawPath();path=path.split("\\?",2)[0];boolean head=method.equals("HEAD");
        // Refuse cross-origin browser requests; TV clients do not send Origin.
        if((h.containsKey("host")&&!h.get("host").equalsIgnoreCase(base.substring(7))&&!h.get("host").equals(address.getHostAddress()))||(h.containsKey("origin")&&!h.get("origin").equals(base))){send(out,403,"text/plain","Forbidden",head);return;}
        Device d=devices.computeIfAbsent(s.getInetAddress().getHostAddress(),k->new Device());d.seen=System.currentTimeMillis();d.agent=h.getOrDefault("user-agent","Unknown device");
        if(method.equals("POST")&&(path.equals("/cd/control")||path.equals("/cm/control"))){int len=Integer.parseInt(h.getOrDefault("content-length","0"));if(len<1||len>65536){send(out,400,"text/plain","Invalid request",false);return;}byte[] body=new byte[len];new DataInputStream(in).readFully(body);soap(out,path,h,new String(body,StandardCharsets.UTF_8));return;}
        if(!method.equals("GET")&&!head){send(out,405,"text/plain","Method not allowed",false);return;}
        if(path.equals("/")){send(out,200,"text/html; charset=utf-8",web(),head);return;}
        if(path.equals("/device.xml")){send(out,200,"text/xml; charset=utf-8",description(),head);return;}
        if(path.equals("/cd.xml")||path.equals("/cm.xml")){send(out,200,"text/xml; charset=utf-8",scpd(path.equals("/cd.xml")),head);return;}
        if(path.startsWith("/thumb/")){String id=path.substring(7);for(Item item:items)if(item.id.equals(id)){byte[] data=thumbs.get(id);if(data==null){try{data=source.thumb(item);}catch(Exception ignoredThumb){}if(data==null||data.length>512000)data=new byte[0];thumbs.put(id,data);}if(data.length>0){header(out,200,"image/jpeg",data.length,"Cache-Control: private, max-age=300\r\n");if(!head)out.write(data);out.flush();return;}break;}send(out,404,"text/plain","No artwork",head);return;}
        if(path.startsWith("/media/")){String id=path.substring(7).split("/",2)[0];for(Item item:items)if(item.id.equals(id)){d.file=item.name;stream(out,item,h,head);return;}}
        send(out,404,"text/plain","Not found",head);
    }catch(Exception ignored){}finally{sockets.remove(s);}}
    static String esc(String s){return s.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&apos;");}
    static void header(OutputStream o,int code,String type,long len,String extra)throws IOException{
        String reason=switch(code){case 200->"OK";case 206->"Partial Content";case 400->"Bad Request";case 403->"Forbidden";case 404->"Not Found";case 405->"Method Not Allowed";case 416->"Range Not Satisfiable";case 500->"Internal Server Error";default->"Error";};
        String h="HTTP/1.1 "+code+" "+reason+"\r\nDate: "+date()+"\r\nServer: Windows/10 UPnP/1.0 MyMediaServer/1.1\r\nConnection: close\r\nContent-Type: "+type+"\r\nContent-Length: "+len+"\r\nX-Content-Type-Options: nosniff\r\n"+extra+"\r\n";o.write(h.getBytes(StandardCharsets.US_ASCII));
    }
    static void send(OutputStream o,int status,String type,String text,boolean head)throws IOException{byte[] b=text.getBytes(StandardCharsets.UTF_8);header(o,status,type,b.length,"");if(!head)o.write(b);o.flush();}
    static long[] range(String r,long size){
        if(size<0)throw new IllegalArgumentException();if(r==null)return new long[]{0,size-1};if(!r.startsWith("bytes=")||r.contains(",")||size==0)throw new IllegalArgumentException();
        String[] p=r.substring(6).split("-",-1);if(p.length!=2)throw new IllegalArgumentException();long a,b;
        if(p[0].isEmpty()){long n=Long.parseLong(p[1]);if(n<=0)throw new IllegalArgumentException();a=Math.max(0,size-n);b=size-1;}else{a=Long.parseLong(p[0]);b=p[1].isEmpty()?size-1:Math.min(size-1,Long.parseLong(p[1]));}
        if(a<0||a>=size||b<a)throw new IllegalArgumentException();return new long[]{a,b};
    }
    void stream(OutputStream out,Item item,Map<String,String> h,boolean head)throws IOException{
        String r=h.get("range");long[] ab;try{ab=range(r,item.size);}catch(IllegalArgumentException e){header(out,416,"text/plain",0,"Content-Range: bytes */"+item.size+"\r\n");out.flush();return;}
        long a=ab[0],b=ab[1],len=b-a+1;String extra="Accept-Ranges: bytes\r\ntransferMode.dlna.org: Streaming\r\ncontentFeatures.dlna.org: "+FEATURES+"\r\n";
        if(r!=null)extra+="Content-Range: bytes "+a+"-"+b+"/"+item.size+"\r\n";
        if(head){header(out,r==null?200:206,item.mime,len,extra);out.flush();return;}
        try(InputStream input=source.open(item,a)){header(out,r==null?200:206,item.mime,len,extra);byte[] buf=new byte[65536];long remaining=len;while(remaining>0){int n=input.read(buf,0,(int)Math.min(buf.length,remaining));if(n<0)break;out.write(buf,0,n);remaining-=n;}out.flush();}
    }
    String url(Item i){return base+"/media/"+i.id+"/"+i.name.replaceAll("[^a-zA-Z0-9._-]","_");}
    String web(){StringBuilder b=new StringBuilder("""
<!doctype html><html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>{{SERVER_NAME}}</title>
<style>
*{box-sizing:border-box}body{margin:0;padding:28px 4vw 60px;background:#101d29;color:#f5f7fa;font:18px Arial,sans-serif}header{display:flex;align-items:center;justify-content:space-between;gap:15px;flex-wrap:wrap}h1{font-size:32px;margin:0}small{color:#a5b7c7}nav{margin:28px 0 16px;display:flex;gap:8px;flex-wrap:wrap}button,select,input{background:#23384b;color:white;border:1px solid #38536a;border-radius:8px;padding:12px 15px;font:inherit}button.active{background:#008b80;border-color:#008b80}button:focus,a:focus,input:focus,select:focus{outline:4px solid #44ffe0;outline-offset:3px}.tools{display:flex;flex-wrap:wrap;gap:10px;margin-bottom:20px}input{flex:1;min-width:180px}select{max-width:100%}.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(170px,1fr));gap:18px}.tile{display:block;text-decoration:none;color:white;border-radius:12px;background:#213344;overflow:hidden;min-width:0}.art{position:relative;aspect-ratio:16/10;background:linear-gradient(135deg,#254d67,#102631);display:flex;align-items:center;justify-content:center;font-size:42px;overflow:hidden}.art img{position:absolute;width:100%;height:100%;object-fit:cover;background:#193246}.tile strong,.tile small{display:block;padding:0 12px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}.tile strong{padding-top:12px}.tile small{padding-bottom:14px;padding-top:5px;font-size:13px}.tile:hover{background:#32506b}.empty{padding:40px 0;color:#a5b7c7}#player{position:fixed;inset:0;background:#080f17;z-index:3;padding:24px;display:none}#player.open{display:flex;flex-direction:column;gap:12px}#player .screen{flex:1;min-height:0;display:flex;align-items:center;justify-content:center}video,img.full{max-width:100%;max-height:100%;object-fit:contain}audio{width:min(90%,700px)}#player a{color:#6fe6d7}#player header{font-size:20px}#count{margin:0 0 14px;color:#a5b7c7}.tile[hidden]{display:none} @media(min-width:1000px){.grid{grid-template-columns:repeat(auto-fill,minmax(220px,1fr))}body{font-size:20px}}
</style></head><body><header><div><h1>{{SERVER_NAME}}</h1><small>Local media library</small></div></header>
<nav id="tabs"><button class="active" data-group="All">All</button><button data-group="Videos">Videos</button><button data-group="Music">Music</button><button data-group="Photos">Photos</button><button data-group="Documents">PDFs</button><button data-group="Recent">Recently opened</button></nav>
<div class="tools"><input id="search" placeholder="Search your library" aria-label="Search"><select id="folder" aria-label="Folder"><option value="">All folders</option></select><select id="sort" aria-label="Sort"><option value="az">A–Z</option><option value="za">Z–A</option><option value="recent">Recently opened</option></select></div><p id="count"></p><div id="grid" class="grid">
""".replace("{{SERVER_NAME}}",esc(friendlyName)));
    for(Item i:items){String symbol=i.group.equals("Videos")?"▶":i.group.equals("Music")?"♫":i.group.equals("Documents")?"PDF":"▧";
        b.append("<a class='tile' href='").append(esc(url(i))).append("' data-id='").append(esc(i.id)).append("' data-group='").append(esc(i.group)).append("' data-folder='").append(esc(i.folder)).append("' data-name='").append(esc(i.name)).append("'><div class='art'>").append(symbol);
        if(!i.group.equals("Documents"))b.append("<img loading='lazy' alt='' src='/thumb/").append(i.id).append("' onerror='this.style.display=&quot;none&quot;'>");
        b.append("</div><strong>").append(esc(i.name)).append("</strong><small>").append(esc(i.folder)).append("</small></a>");
    }
    return b.append("""
</div><div id="player" role="dialog" aria-label="Media player"><header><button id="close">← Back to library</button><strong id="now"></strong><a id="direct" href="#">Open original</a></header><div class="screen" id="screen"></div></div><script>
(function(){var grid=document.getElementById('grid'),tiles=Array.prototype.slice.call(grid.querySelectorAll('.tile')), tabs=document.getElementById('tabs'),folder=document.getElementById('folder'),search=document.getElementById('search'),sort=document.getElementById('sort'),player=document.getElementById('player'),screen=document.getElementById('screen'), group='All',history={},last=null;
try{history=JSON.parse(localStorage.getItem('mediaHistoryV2')||'{}')||{}}catch(e){}
var folders={};tiles.forEach(function(t){folders[t.dataset.folder]=true});Object.keys(folders).sort().forEach(function(f){var o=document.createElement('option');o.value=f;o.textContent=f;folder.appendChild(o)});
function filter(){var q=search.value.toLowerCase(),n=0;tiles.sort(function(a,b){if(sort.value==='recent'||group==='Recent')return (history[b.dataset.id]||0)-(history[a.dataset.id]||0);return a.dataset.name.localeCompare(b.dataset.name)*(sort.value==='za'?-1:1)});tiles.forEach(function(t){grid.appendChild(t);var d=t.dataset;var ok=(group==='All'||group===d.group||(group==='Recent'&&history[d.id]))&&(!folder.value||d.folder===folder.value)&&(d.name+' '+d.folder).toLowerCase().indexOf(q)!==-1;t.hidden=!ok;if(ok)n++});document.getElementById('count').textContent=n+' items';}
tabs.onclick=function(e){if(!e.target.dataset.group)return;group=e.target.dataset.group;Array.prototype.forEach.call(tabs.children,function(b){b.classList.toggle('active',b===e.target)});filter();};search.oninput=filter;folder.onchange=filter;sort.onchange=filter;
grid.onclick=function(e){var tile=e.target.closest('.tile');if(!tile)return;var d=tile.dataset;history[d.id]=Date.now();try{localStorage.setItem('mediaHistoryV2',JSON.stringify(history))}catch(err){}if(d.group==='Documents')return;e.preventDefault();last=tile;screen.innerHTML='';var m=document.createElement(d.group==='Videos'?'video':d.group==='Music'?'audio':'img');m.src=tile.href;m.controls=true;m.autoplay=true;m.className='full';screen.appendChild(m);document.getElementById('now').textContent=d.name;document.getElementById('direct').href=tile.href;player.classList.add('open');document.getElementById('close').focus();};
function close(){player.classList.remove('open');screen.innerHTML='';filter();if(last)last.focus()}document.getElementById('close').onclick=close;
document.addEventListener('keydown',function(e){if(e.key==='Escape'&&player.classList.contains('open')){close();return}if(player.classList.contains('open')||!document.activeElement.classList.contains('tile')||['ArrowLeft','ArrowRight','ArrowUp','ArrowDown'].indexOf(e.key)<0)return;var shown=tiles.filter(function(t){return !t.hidden}),i=shown.indexOf(document.activeElement),col=Math.max(1,Math.round(grid.clientWidth/(shown[0].clientWidth+18))),delta={ArrowLeft:-1,ArrowRight:1,ArrowUp:-col,ArrowDown:col}[e.key];if(shown[i+delta]){e.preventDefault();shown[i+delta].focus()}});filter();
})();</script></body></html>
""").toString();}
    String description(){return "<?xml version=\"1.0\"?><root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><device><deviceType>"+DEVICE+"</deviceType><friendlyName>"+esc(friendlyName)+"</friendlyName><manufacturer>My Media Server</manufacturer><modelName>My Media Server</modelName><modelNumber>2.0</modelNumber><UDN>"+uuid+"</UDN><dlna:X_DLNADOC>DMS-1.50</dlna:X_DLNADOC><serviceList>"+service(CD,"ContentDirectory","cd")+service(CM,"ConnectionManager","cm")+"</serviceList><presentationURL>/</presentationURL></device></root>";}
    static String service(String type,String name,String p){return "<service><serviceType>"+type+"</serviceType><serviceId>urn:upnp-org:serviceId:"+name+"</serviceId><SCPDURL>/"+p+".xml</SCPDURL><controlURL>/"+p+"/control</controlURL><eventSubURL>/"+p+"/event</eventSubURL></service>";}
    // State variable definitions are shared by the SOAP API and service descriptions.
    static final String[][] CDA={{"Browse","ObjectID:ObjectID:i","BrowseFlag:BrowseFlag:i","Filter:Filter:i","StartingIndex:Index:i","RequestedCount:Count:i","SortCriteria:SortCriteria:i","Result:Result:o","NumberReturned:Count:o","TotalMatches:Count:o","UpdateID:UpdateID:o"},{"GetSearchCapabilities","SearchCaps:SearchCapabilities:o"},{"GetSortCapabilities","SortCaps:SortCapabilities:o"},{"GetSystemUpdateID","Id:SystemUpdateID:o"}};
    static final String[][] CMA={{"GetProtocolInfo","Source:SourceProtocolInfo:o","Sink:SinkProtocolInfo:o"},{"GetCurrentConnectionIDs","ConnectionIDs:CurrentConnectionIDs:o"},{"GetCurrentConnectionInfo","ConnectionID:ConnectionID:i","RcsID:RcsID:o","AVTransportID:AVTransportID:o","ProtocolInfo:ProtocolInfo:o","PeerConnectionManager:PeerConnectionManager:o","PeerConnectionID:ConnectionID:o","Direction:Direction:o","Status:ConnectionStatus:o"}};
    static String scpd(boolean cd){StringBuilder a=new StringBuilder("<?xml version=\"1.0\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\"><specVersion><major>1</major><minor>0</minor></specVersion><actionList>"); Set<String> states=new LinkedHashSet<>();
        for(String[] action:cd?CDA:CMA){a.append("<action><name>").append(action[0]).append("</name><argumentList>");for(int i=1;i<action.length;i++){String[] s=action[i].split(":");states.add(s[1]);a.append("<argument><name>").append(s[0]).append("</name><direction>").append(s[2].equals("i")?"in":"out").append("</direction><relatedStateVariable>").append(var(s[1])).append("</relatedStateVariable></argument>");}a.append("</argumentList></action>");}a.append("</actionList><serviceStateTable>");
        for(String s:states){String type=Arrays.asList("Index","Count","UpdateID","SystemUpdateID").contains(s)?"ui4":Arrays.asList("ConnectionID","RcsID","AVTransportID").contains(s)?"i4":"string";a.append("<stateVariable sendEvents=\"no\"><name>").append(var(s)).append("</name><dataType>").append(type).append("</dataType>");if(s.equals("BrowseFlag"))a.append("<allowedValueList><allowedValue>BrowseMetadata</allowedValue><allowedValue>BrowseDirectChildren</allowedValue></allowedValueList>");a.append("</stateVariable>");}return a.append("</serviceStateTable></scpd>").toString();}
    static String var(String v){return Arrays.asList("SearchCapabilities","SortCapabilities","SystemUpdateID","SourceProtocolInfo","SinkProtocolInfo","CurrentConnectionIDs").contains(v)?v:"A_ARG_TYPE_"+v;}
    static String val(Document d,String name){NodeList n=d.getElementsByTagNameNS("*",name);return n.getLength()==0?"":n.item(0).getTextContent();}
    static String tag(String n,String v){return "<"+n+">"+esc(v)+"</"+n+">";}
    void soap(OutputStream o,String path,Map<String,String> h,String body)throws Exception{
        String action=h.getOrDefault("soapaction","").replace("\"","");int hash=action.lastIndexOf('#');action=hash>=0?action.substring(hash+1):"";
        String type=path.startsWith("/cd")?CD:CM;String r;
        try{
            switch(action){
                case "Browse": {
                    if(!type.equals(CD))throw new IllegalArgumentException();
                    DocumentBuilderFactory f=DocumentBuilderFactory.newInstance();f.setNamespaceAware(true);f.setExpandEntityReferences(false);
                    if(body.toUpperCase(Locale.ROOT).contains("<!DOCTYPE")||body.toUpperCase(Locale.ROOT).contains("<!ENTITY"))throw new IllegalArgumentException();
                    javax.xml.parsers.DocumentBuilder builder=f.newDocumentBuilder();builder.setEntityResolver((publicId,systemId)->{throw new org.xml.sax.SAXException("External entity blocked");});Document d=builder.parse(new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8)));
                    String id=val(d,"ObjectID");boolean meta=val(d,"BrowseFlag").equals("BrowseMetadata");int start=Math.max(0,Integer.parseInt(val(d,"StartingIndex"))), count=Math.max(0,Integer.parseInt(val(d,"RequestedCount")));r=browse(id,meta,start,count);break;
                }
                case "GetSearchCapabilities":r=tag("SearchCaps","");break;
                case "GetSortCapabilities":r=tag("SortCaps","");break;
                case "GetSystemUpdateID":r=tag("Id",""+update);break;
                case "GetProtocolInfo":r=tag("Source",protocols())+tag("Sink","");break;
                case "GetCurrentConnectionIDs":r=tag("ConnectionIDs","0");break;
                case "GetCurrentConnectionInfo":r=tag("RcsID","-1")+tag("AVTransportID","-1")+tag("ProtocolInfo","")+tag("PeerConnectionManager","")+tag("PeerConnectionID","-1")+tag("Direction","Output")+tag("Status","OK");break;
                default: fault(o,401,"Invalid Action");return;
            }
        }catch(Exception e){fault(o,701,"No Such Object or invalid arguments");return;}
        send(o,200,"text/xml; charset=utf-8","<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body><u:"+action+"Response xmlns:u=\""+type+"\">"+r+"</u:"+action+"Response></s:Body></s:Envelope>",false);
    }
    String protocols(){Set<String> types=new LinkedHashSet<>();for(Item i:items)if(!i.group.equals("Documents"))types.add("http-get:*:"+i.mime+":*");if(types.isEmpty())types.addAll(Arrays.asList("http-get:*:video/mp4:*","http-get:*:audio/mpeg:*","http-get:*:image/jpeg:*"));return String.join(",",types);}
    void fault(OutputStream o,int code,String msg)throws IOException{send(o,500,"text/xml; charset=utf-8","<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\"><s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring><detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\"><errorCode>"+code+"</errorCode><errorDescription>"+esc(msg)+"</errorDescription></UPnPError></detail></s:Fault></s:Body></s:Envelope>",false);}
    static final String[] GROUPS={"Videos","Music","Photos"};
    static String folderId(String group,String folder){return "f"+UUID.nameUUIDFromBytes((group+"|"+folder).getBytes(StandardCharsets.UTF_8));}
    String browse(String id,boolean meta,int start,int count){
        List<Item> snapshot=items;List<String> nodes=new ArrayList<>();boolean known=id.equals("0")||Arrays.asList(GROUPS).contains(id)||id.equals("Folders");
        if(meta&&id.equals("0"))nodes.add(container("0","-1",friendlyName,4));
        else if(id.equals("0")){for(String g:GROUPS)nodes.add(container(g,"0",g,(int)snapshot.stream().filter(i->i.group.equals(g)).count()));nodes.add(container("Folders","0","Folders",-1));}
        else if(Arrays.asList(GROUPS).contains(id)){if(meta)nodes.add(container(id,"0",id,(int)snapshot.stream().filter(i->i.group.equals(id)).count()));else for(Item i:snapshot)if(i.group.equals(id))nodes.add(didl(i,i.group,i.id));}
        else if(id.equals("Folders")){Map<String,Integer> paths=new TreeMap<>(String.CASE_INSENSITIVE_ORDER);for(Item i:snapshot)if(!i.group.equals("Documents"))paths.merge(i.folder,1,Integer::sum);if(meta)nodes.add(container("Folders","0","Folders",paths.size()));else for(Map.Entry<String,Integer> e:paths.entrySet())nodes.add(container(folderId("Folders",e.getKey()),"Folders",e.getKey(),e.getValue()));}
        else if(id.matches("f[0-9a-f-]{36}")){String folder=null;for(Item i:snapshot)if(folderId("Folders",i.folder).equals(id)){folder=i.folder;break;}if(folder!=null){known=true;final String f=folder;if(meta)nodes.add(container(id,"Folders",f,(int)snapshot.stream().filter(i->i.folder.equals(f)&&!i.group.equals("Documents")).count()));else for(Item i:snapshot)if(i.folder.equals(f)&&!i.group.equals("Documents"))nodes.add(didl(i,id,id+"."+i.id));}}
        else {String original=id;String parent=null;int dot=id.indexOf('.');if(dot>0){parent=id.substring(0,dot);original=id.substring(dot+1);}for(Item i:snapshot)if(i.id.equals(original)&&!i.group.equals("Documents")){known=true;if(meta)nodes.add(didl(i,parent==null?i.group:parent,id));break;}}
        if(!known)throw new IllegalArgumentException("Unknown Object");
        int total=nodes.size(),from=Math.min(start,total),to=count==0?total:(int)Math.min(total,(long)from+count);
        String result="<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"+String.join("",nodes.subList(from,to))+"</DIDL-Lite>";
        return tag("Result",result)+tag("NumberReturned",""+(to-from))+tag("TotalMatches",""+total)+tag("UpdateID",""+update);
    }
    static String container(String id,String parent,String title,int children){return "<container id=\""+id+"\" parentID=\""+parent+"\" restricted=\"1\" searchable=\"0\" childCount=\""+children+"\">"+tag("dc:title",title)+tag("upnp:class","object.container.storageFolder")+"</container>";}
    String didl(Item i,String parent,String objectId){String cls=i.group.equals("Videos")?"object.item.videoItem":i.group.equals("Music")?"object.item.audioItem.musicTrack":"object.item.imageItem.photo";return "<item id=\""+objectId+"\" parentID=\""+parent+"\" restricted=\"1\">"+tag("dc:title",i.name)+tag("upnp:class",cls)+(!i.group.equals("Documents")?tag("upnp:albumArtURI",base+"/thumb/"+i.id):"")+"<res protocolInfo=\"http-get:*:"+esc(i.mime)+":"+FEATURES+"\" size=\""+i.size+"\">"+esc(url(i))+"</res></item>";}
    public void close(){running=false;announce("ssdp:byebye");closeChannel(ssdp);closeChannel(announceSocket);try{if(http!=null)http.close();}catch(IOException ignored){}for(Socket s:sockets)try{s.close();}catch(IOException ignored){}pool.shutdownNow();}
}
