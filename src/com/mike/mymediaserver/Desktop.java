package com.mike.mymediaserver;

import javax.swing.*;
import javax.swing.border.*;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import java.awt.*;
import java.awt.datatransfer.StringSelection;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.List;
import java.util.concurrent.*;
import java.util.prefs.Preferences;

public final class Desktop {
    final Preferences config=Preferences.userNodeForPackage(Desktop.class);
    final JFrame frame=new JFrame("My Media Server · Windows V1.2");
    final DefaultListModel<String> folders=new DefaultListModel<>();
    final JList<String> list=new JList<>(folders);
    final JComboBox<Nic> networks=new JComboBox<>();
    final JTextField serverName=new JTextField(22);
    final JButton saveName=new JButton("Save name");
    JLabel heading;
    final JLabel diagnostics=new JLabel("Discovery not started");
    final JLabel state=new JLabel("Server stopped"), link=new JLabel("Choose a network and start the server"), stats=new JLabel("0 videos · 0 music · 0 photos · 0 PDFs");
    final JButton start=new JButton("Start server"), rescan=new JButton("Rescan"), copy=new JButton("Copy TV address"), browse=new JButton("Open TV library"), add=new JButton("Add folder"), remove=new JButton("Remove folder");
    final JCheckBox dedupe=new JCheckBox("Hide exact duplicates (slower scan)"), auto=new JCheckBox("Rescan every 5 minutes",true), startup=new JCheckBox("Start sharing when app opens");
    final JTextArea devices=new JTextArea(7,45);
    final ExecutorService executor=Executors.newSingleThreadExecutor();
    volatile MediaServer server;volatile boolean busy;volatile long scanTime;volatile String info="";volatile int duplicates;
    static final Color BG=new Color(16,29,41), CARD=new Color(33,51,68), FG=new Color(240,247,250), ACCENT=new Color(0,139,128);
    static final class Nic {final NetworkInterface ni;final InterfaceAddress ia;Nic(NetworkInterface n,InterfaceAddress a){ni=n;ia=a;}public String toString(){return ni.getDisplayName()+" · "+ia.getAddress().getHostAddress();}}
    static void mainUI(){new Desktop().init();}
    public static void main(String[] args){System.setProperty("java.net.preferIPv4Stack","true");SwingUtilities.invokeLater(Desktop::mainUI);}
    JPanel panel(){JPanel p=new JPanel();p.setLayout(new BoxLayout(p,BoxLayout.Y_AXIS));p.setBackground(CARD);p.setBorder(new EmptyBorder(14,16,14,16));return p;}
    JLabel title(String t,int size){JLabel l=new JLabel(t);l.setForeground(FG);l.setFont(new Font("Segoe UI",Font.BOLD,size));return l;}
    JPanel row(Component...cs){JPanel p=new JPanel(new FlowLayout(FlowLayout.LEFT,6,4));p.setOpaque(false);for(Component c:cs)p.add(c);return p;}
    void init(){
        try{UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());}catch(Exception ignored){}
        frame.setDefaultCloseOperation(JFrame.DO_NOTHING_ON_CLOSE);
        frame.addWindowListener(new java.awt.event.WindowAdapter(){public void windowClosing(java.awt.event.WindowEvent e){if(server!=null&&JOptionPane.showConfirmDialog(frame,"Closing stops streaming. Close the server?","My Media Server",JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION)return;stop();executor.shutdownNow();System.exit(0);}});
        JPanel body=new JPanel();body.setLayout(new BoxLayout(body,BoxLayout.Y_AXIS));body.setBackground(BG);body.setBorder(new EmptyBorder(20,20,20,20));
        JPanel header=panel();heading=title("My Media Server",30);header.add(heading);header.add(title("Windows · Local media sharing",14));body.add(header);body.add(Box.createVerticalStrut(12));
        JPanel top=panel();top.add(title("Server & network",19));top.add(row(title("Server name",14),serverName,saveName));top.add(title("Stop the server before changing its TV name.",12));state.setForeground(FG);link.setForeground(new Color(114,234,218));stats.setForeground(FG);top.add(state);diagnostics.setForeground(FG);top.add(diagnostics);top.add(row(networks,start,rescan));top.add(link);top.add(row(copy,browse));top.add(stats);body.add(top);body.add(Box.createVerticalStrut(12));
        JPanel lib=panel();lib.add(title("Shared folders",19));list.setVisibleRowCount(5);lib.add(new JScrollPane(list));lib.add(row(add,remove));for(JCheckBox c:new JCheckBox[]{dedupe,auto,startup}){c.setOpaque(false);c.setForeground(FG);lib.add(c);}body.add(lib);body.add(Box.createVerticalStrut(12));
        JPanel dev=panel();dev.add(title("Recent devices",19));devices.setEditable(false);devices.setLineWrap(true);devices.setWrapStyleWord(true);dev.add(new JScrollPane(devices));dev.add(title("Use only a trusted private network. No login required by DLNA.",13));body.add(dev);
        frame.setContentPane(new JScrollPane(body));frame.setSize(770,790);frame.setMinimumSize(new Dimension(590,550));frame.setLocationRelativeTo(null);
        int n=config.getInt("count",0);for(int i=0;i<n;i++){String f=config.get("folder"+i,"");if(!f.isEmpty())folders.addElement(f);}
        serverName.setText(config.get("serverName","My Media Server (Windows)"));updateNameDisplay(serverName.getText());saveName.addActionListener(e->persistName());serverName.addActionListener(e->persistName());
        auto.setSelected(config.getBoolean("auto",true));dedupe.setSelected(config.getBoolean("dedupe",false));startup.setSelected(config.getBoolean("startup",false));loadNetworks();
        add.addActionListener(e->{JFileChooser chooser=new JFileChooser();chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);chooser.setMultiSelectionEnabled(true);if(chooser.showOpenDialog(frame)==JFileChooser.APPROVE_OPTION){for(File f:chooser.getSelectedFiles())if(!folders.contains(f.getAbsolutePath()))folders.addElement(f.getAbsolutePath());save();if(server!=null)scan();}});
        remove.addActionListener(e->{if(list.isSelectionEmpty())return;stop();for(String s:list.getSelectedValuesList())folders.removeElement(s);save();});
        start.addActionListener(e->{if(server!=null)stop();else launch();});
        rescan.addActionListener(e->scan());copy.addActionListener(e->{if(server!=null)Toolkit.getDefaultToolkit().getSystemClipboard().setContents(new StringSelection(server.base),null);});
        browse.addActionListener(e->{try{if(server!=null)java.awt.Desktop.getDesktop().browse(URI.create(server.base));}catch(Exception ex){JOptionPane.showMessageDialog(frame,ex.getMessage());}});
        dedupe.addActionListener(e->{save();if(server!=null)scan();});auto.addActionListener(e->save());startup.addActionListener(e->save());networks.addActionListener(e->save());
        new javax.swing.Timer(1200,e->tick()).start();frame.setVisible(true);tick();
        if(startup.isSelected()&&!folders.isEmpty())launch();
    }
    void loadNetworks(){try{String last=config.get("network","");Enumeration<NetworkInterface> en=NetworkInterface.getNetworkInterfaces();while(en.hasMoreElements()){NetworkInterface ni=en.nextElement();if(!ni.isUp()||ni.isLoopback())continue;for(InterfaceAddress a:ni.getInterfaceAddresses())if(a.getAddress() instanceof Inet4Address&&a.getAddress().isSiteLocalAddress()&&a.getNetworkPrefixLength()>0){Nic nic=new Nic(ni,a);networks.addItem(nic);if(nic.toString().equals(last))networks.setSelectedItem(nic);}}}catch(Exception e){info=e.getMessage();}}
    void save(){config.putInt("count",folders.size());for(int i=0;i<folders.size();i++)config.put("folder"+i,folders.get(i));config.putBoolean("auto",auto.isSelected());config.putBoolean("dedupe",dedupe.isSelected());config.putBoolean("startup",startup.isSelected());if(networks.getSelectedItem()!=null)config.put("network",networks.getSelectedItem().toString());}
    void updateNameDisplay(String value){heading.setText(value);frame.setTitle(value+" · Windows V1.2");}
    static String validateName(String value){
        String n=value==null?"":value.strip();
        if(n.isEmpty()||n.codePointCount(0,n.length())>64||n.codePoints().anyMatch(c->Character.isISOControl(c)||(c>=0xD800&&c<=0xDFFF)||c==0xFFFE||c==0xFFFF))throw new IllegalArgumentException("Enter a server name of 1–64 characters, without control characters.");
        return n;
    }
    boolean persistName(){if(server!=null)return false;try{String name=validateName(serverName.getText());config.put("serverName",name);serverName.setText(name);updateNameDisplay(name);return true;}catch(IllegalArgumentException ex){JOptionPane.showMessageDialog(frame,ex.getMessage());return false;}}
    void launch(){if(!persistName())return;Nic nic=(Nic)networks.getSelectedItem();if(nic==null||folders.isEmpty()){JOptionPane.showMessageDialog(frame,"Choose your home network and at least one folder.");return;}if(JOptionPane.showConfirmDialog(frame,"Anyone on this selected private subnet can access the shared files while running. Continue?","Local sharing",JOptionPane.YES_NO_OPTION)!=JOptionPane.YES_OPTION)return;
        try{String uuid=config.get("uuid","");if(uuid.isEmpty()){uuid=UUID.randomUUID().toString();config.put("uuid",uuid);}
            MediaServer newServer=new MediaServer(nic.ia.getAddress(),nic.ni,nic.ia.getNetworkPrefixLength(),uuid,new MediaServer.Source(){public InputStream open(MediaServer.Item item,long offset)throws IOException{Path p=Path.of(item.uri);if(!p.toRealPath().equals(p)||Files.isSymbolicLink(p))throw new IOException("File moved");FileInputStream in=new FileInputStream(p.toFile());try{in.getChannel().position(offset);return in;}catch(Exception e){in.close();throw e;}}public byte[] thumb(MediaServer.Item i)throws IOException{return artwork(i);}});
            newServer.friendlyName=config.get("serverName","My Media Server (Windows)");newServer.start();server=newServer;info="Starting";scan();
        }catch(Exception ex){JOptionPane.showMessageDialog(frame,"Could not start: "+ex.getMessage());}tick();}
    void stop(){MediaServer s=server;server=null;if(s!=null)s.close();info="Server stopped";tick();}
    void scan(){MediaServer s=server;if(s==null||busy)return;busy=true;info="Scanning folders…";List<String> roots=Collections.list(folders.elements());boolean hide=dedupe.isSelected();executor.execute(()->{try{List<MediaServer.Item> found=index(roots,()->server!=s);int before=found.size();if(hide)found=deduplicate(found,()->server!=s);duplicates=before-found.size();found.sort(Comparator.comparing(i->i.name.toLowerCase(Locale.ROOT)));if(server==s){s.setItems(found);scanTime=System.currentTimeMillis();info=found.size()+" files shared"+(duplicates>0?" · "+duplicates+" duplicates hidden":"");}}catch(Exception e){info="Scan failed: "+e.getMessage();}finally{busy=false;}});}
    interface Cancel{boolean cancelled();}
    static List<MediaServer.Item> index(List<String> roots,Cancel cancel){List<MediaServer.Item> items=new ArrayList<>();Set<Path> seen=new HashSet<>();for(String root:roots){
        try{Path base=Path.of(root).toRealPath();try(java.util.stream.Stream<Path> walk=Files.walk(base,64)){Iterator<Path> paths=walk.iterator();while(paths.hasNext()&&!cancel.cancelled()&&items.size()<50000){Path p=paths.next();try{if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.isHidden(p)||!p.toRealPath().equals(p)||!seen.add(p))continue;String name=p.getFileName().toString(),mime=mime(name);if(mime==null)continue;String group=mime.startsWith("video/")?"Videos":mime.startsWith("audio/")?"Music":mime.startsWith("image/")?"Photos":"Documents";String folder=base.getFileName()==null?base.toString():base.getFileName().toString();if(!base.equals(p.getParent()))folder+="/"+base.relativize(p.getParent()).toString().replace('\\','/');items.add(new MediaServer.Item(UUID.nameUUIDFromBytes(p.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-",""),name,mime,p.toString(),group,folder,Files.size(p)));}catch(Exception ignored){}}}}catch(Exception ignored){}
        }return items;}
    static String mime(String n){String e=n.substring(n.lastIndexOf('.')+1).toLowerCase(Locale.ROOT);return switch(e){case "mp4","m4v"->"video/mp4";case "mkv"->"video/x-matroska";case "avi"->"video/x-msvideo";case "mov"->"video/quicktime";case "mpeg","mpg"->"video/mpeg";case "ts","m2ts"->"video/mp2t";case "webm"->"video/webm";case "wmv"->"video/x-ms-wmv";case "mp3"->"audio/mpeg";case "m4a"->"audio/mp4";case "aac"->"audio/aac";case "wav"->"audio/wav";case "flac"->"audio/flac";case "ogg"->"audio/ogg";case "wma"->"audio/x-ms-wma";case "jpg","jpeg"->"image/jpeg";case "png"->"image/png";case "gif"->"image/gif";case "bmp"->"image/bmp";case "webp"->"image/webp";case "pdf"->"application/pdf";default->null;};}
    static List<MediaServer.Item> deduplicate(List<MediaServer.Item> items,Cancel cancel){Map<Long,Integer> sizes=new HashMap<>();for(MediaServer.Item i:items)sizes.merge(i.size,1,Integer::sum);Set<String> hashes=new HashSet<>();List<MediaServer.Item> out=new ArrayList<>();for(MediaServer.Item i:items){if(cancel.cancelled())break;if(sizes.get(i.size)<2){out.add(i);continue;}try(InputStream in=Files.newInputStream(Path.of(i.uri))){MessageDigest md=MessageDigest.getInstance("SHA-256");byte[] buf=new byte[65536];int n;while(!cancel.cancelled()&&(n=in.read(buf))!=-1)md.update(buf,0,n);if(hashes.add(Arrays.toString(md.digest())))out.add(i);}catch(Exception ex){out.add(i);}}return out;}
    static byte[] artwork(MediaServer.Item i)throws IOException{Path file=Path.of(i.uri);if(!file.toRealPath().equals(file)||Files.isSymbolicLink(file))return null;if(!i.group.equals("Photos")){String name=file.getFileName().toString();int dot=name.lastIndexOf('.');Path candidate=file.resolveSibling((dot>0?name.substring(0,dot):name)+".jpg");if(!Files.isRegularFile(candidate,LinkOption.NOFOLLOW_LINKS)||!candidate.toRealPath().equals(candidate))return null;file=candidate;}
        try(ImageInputStream in=ImageIO.createImageInputStream(file.toFile())){if(in==null)return null;Iterator<ImageReader> readers=ImageIO.getImageReaders(in);if(!readers.hasNext())return null;ImageReader r=readers.next();try{r.setInput(in);int w=r.getWidth(0),h=r.getHeight(0),sub=Math.max(1,Math.max(w,h)/640);var param=r.getDefaultReadParam();param.setSourceSubsampling(sub,sub,0,0);BufferedImage image=r.read(0,param);double scale=Math.min(1,320.0/Math.max(image.getWidth(),image.getHeight()));BufferedImage out=new BufferedImage(Math.max(1,(int)(image.getWidth()*scale)),Math.max(1,(int)(image.getHeight()*scale)),BufferedImage.TYPE_INT_RGB);Graphics2D g=out.createGraphics();g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BILINEAR);g.drawImage(image,0,0,out.getWidth(),out.getHeight(),null);g.dispose();ByteArrayOutputStream bytes=new ByteArrayOutputStream();ImageIO.write(out,"jpg",bytes);return bytes.toByteArray();}finally{r.dispose();}}}
    void tick(){MediaServer s=server;boolean on=s!=null;start.setText(on?"Stop server":"Start server");rescan.setEnabled(on&&!busy);copy.setEnabled(on);browse.setEnabled(on);networks.setEnabled(!on);serverName.setEnabled(!on);saveName.setEnabled(!on);add.setEnabled(!busy);state.setText(on?info+" · "+s.discovery:info.isEmpty()?"Server stopped":info);diagnostics.setText(on?"SSDP: "+s.discoveryReplies+" replies · "+s.announcements+" announcements · "+s.discoveryDetail:"Discovery not started");diagnostics.setToolTipText(on?s.discoveryDetail:null);link.setText(on?s.base:"Choose a network and start the server");int v=0,m=0,p=0,d=0;StringBuilder b=new StringBuilder();if(on){for(MediaServer.Item i:s.items){switch(i.group){case "Videos"->v++;case "Music"->m++;case "Photos"->p++;default->d++;}}for(var entry:s.devices.entrySet()){MediaServer.Device dev=entry.getValue();if(System.currentTimeMillis()-dev.seen<300000)b.append(entry.getKey()).append(" · ").append(dev.file.isEmpty()?"Browsing":dev.file).append("\n");}if(auto.isSelected()&&!busy&&System.currentTimeMillis()-scanTime>300000)scan();}
        stats.setText(v+" videos · "+m+" music · "+p+" photos · "+d+" PDFs");String txt=b.length()==0?"None in the last 5 minutes":b.toString();if(!txt.equals(devices.getText()))devices.setText(txt);}
}
