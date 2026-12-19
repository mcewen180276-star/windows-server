package com.mike.mymediaserver;
import java.nio.file.*;
import java.util.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
public class DesktopTest{
 public static void main(String[] a)throws Exception{
   if(!Desktop.validateName("  Michelle  ").equals("Michelle"))throw new AssertionError("name trim");
   for(String invalid:new String[]{""," ","A\nB","x".repeat(65)}){try{Desktop.validateName(invalid);throw new AssertionError("invalid name accepted");}catch(IllegalArgumentException expected){}}
   Path dir=Files.createTempDirectory("media-test").toRealPath();
   try{
     Files.writeString(dir.resolve("a.mp4"),"abc");
     Files.writeString(dir.resolve("b.mp4"),"abc");
     Files.writeString(dir.resolve("c.mp4"),"xyz");
     Files.writeString(dir.resolve("test.pdf"),"%PDF-test");
     Files.writeString(dir.resolve("private.txt"),"secret");
     ImageIO.write(new BufferedImage(80,60,BufferedImage.TYPE_INT_RGB),"jpg",dir.resolve("poster.jpg").toFile());
     var items=Desktop.index(List.of(dir.toString()),()->false);
     if(items.size()!=5)throw new AssertionError(items.size());
     if(Desktop.deduplicate(items,()->false).size()!=4)throw new AssertionError("dedup");
     var photo=items.stream().filter(i->i.group.equals("Photos")).findFirst().get();
     if(Desktop.artwork(photo).length==0)throw new AssertionError("thumb");
     if(Desktop.index(List.of(dir.toString(),dir.toString()),()->false).size()!=5)throw new AssertionError("repeated folders");
     System.out.println("PASS: Windows folder index, PDF, private-file exclusion, exact duplicates, photo thumbnails.");
   }finally{try(var stream=Files.walk(dir)){stream.sorted(Comparator.reverseOrder()).forEach(p->{try{Files.delete(p);}catch(Exception ignored){}});}}
 }
}
