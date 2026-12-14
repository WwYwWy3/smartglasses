package dev.framebridge.glasses;

import dev.framebridge.Wire;
import dev.framebridge.FrameReply;
import org.json.*;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.*;
import javax.imageio.ImageIO;

public final class Loopback {
    static void check(boolean ok) { if (!ok) throw new AssertionError(); }
    static JSONObject answer(long id, boolean full) throws Exception {
        int angle=(int)(id%4)*90;
        boolean swap=angle==90 || angle==270;
        JSONArray boxes=new JSONArray();
        if(id%2==1)boxes.put(new JSONObject().put("label","示例甲")
                .put("similarity",.81).put("xyxy",new JSONArray("[0.2,0.1,0.6,0.7]")));
        return new JSONObject().put("frameId",id).put("rotation",angle)
            .put("width",swap?480:640).put("height",swap?640:480)
            .put("result",new JSONObject().put("text","图像收到").put("boxes",boxes).put("preview",full));
    }
    static void rejectBroken() throws Exception {
        ExecutorService bg=Executors.newSingleThreadExecutor();
        byte[] jpeg=makeJpeg();
        try(ServerSocket listener=new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            String key=Wire.newCode();
            Future<Boolean> sender=bg.submit(()->{
                try(Socket s=listener.accept()) {
                    Wire w=new Wire(s,key,false);
                    for(byte[] bad:new byte[][]{Wire.frame(2,90,jpeg),Wire.frame(1,0,jpeg),Wire.frame(1,90,new byte[20])}){
                        w.send(answer(1,true).toString().getBytes(StandardCharsets.UTF_8));
                        w.send(bad);
                    }
                    w.send(answer(10,false).toString().getBytes(StandardCharsets.UTF_8));
                    return true;
                }
            });
            try(Socket s=new Socket(listener.getInetAddress(),listener.getLocalPort())) {
                Wire w=new Wire(s,key,true);
                for(int n=0;n<4;n++){
                    try { FrameReply.receive(w,1); throw new AssertionError("invalid frame accepted"); }
                    catch(IOException expected) { }
                }
            }
            check(sender.get(5,TimeUnit.SECONDS));
            System.out.println("Mismatched JSON, JPEG frame ID, rotation and invalid image rejected");
        } finally {bg.shutdownNow();}
    }
    static void yuv() {
        byte[] out = new byte[12], row = new byte[8];
        Yuv.copy(ByteBuffer.wrap(new byte[]{99,1,2,3,4,0,0,5,6,7,8},1,10),6,1,4,2,out,0,1,row);
        Yuv.copy(ByteBuffer.wrap(new byte[]{9,0,11}),4,2,2,1,out,9,2,row);
        Yuv.copy(ByteBuffer.wrap(new byte[]{10,0,12}),4,2,2,1,out,8,2,row);
        check(Arrays.equals(out,new byte[]{1,2,3,4,5,6,7,8,10,9,12,11}));
        byte[] padded = new byte[8];
        Yuv.copy(ByteBuffer.wrap(new byte[]{1,2,99,99,3,4}),4,1,2,2,padded,0,2,row);
        check(Arrays.equals(padded,new byte[]{1,0,2,0,3,0,4,0}));
    }
    static byte[] makeJpeg() throws Exception {
        BufferedImage bmp = new BufferedImage(640,480, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(1);
        for (int y=0;y<480;y++) for (int x=0;x<640;x++)
            bmp.setRGB(x,y,((x%256)<<16) | ((y%256)<<8) | r.nextInt(200));
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        check(ImageIO.write(bmp,"jpg",bos)); return bos.toByteArray();
    }
    static void roundTrip(boolean match, int n, boolean toggle) throws Exception {
        ExecutorService bg = Executors.newSingleThreadExecutor();
        byte[] jpg = makeJpeg();
        try (ServerSocket server = new ServerSocket(0,1,InetAddress.getLoopbackAddress())) {
            String code = Wire.newCode();
            check(Wire.normalize(Wire.format(code)).equals(code));
            Future<Boolean> task = bg.submit(() -> {
                try (Socket s = server.accept()) {
                    Wire w = new Wire(s,code,false);
                    for (int i=1;i<=n;i++) {
                        byte[] p = w.receive(Wire.MAX_FRAME);
                        ByteBuffer head = ByteBuffer.wrap(p);
                        check(head.getLong()==i && head.getInt()==270);
                        check(Arrays.equals(jpg,Arrays.copyOfRange(p,12,p.length)));
                        if (i==1) {
                            BufferedImage b = ImageIO.read(new ByteArrayInputStream(p,12,p.length-12));
                            check(b.getWidth()==640 && b.getHeight()==480);
                        }
                        boolean full=!toggle || (i%3!=0);
                        int size=FrameReply.send(w,answer(i,full),p);
                        check(full ? size>p.length : size<512);
                    }
                    return true;
                } catch (IOException ex) { if (match) throw ex; return false; }
            });
            try (Socket client = new Socket(server.getInetAddress(),server.getLocalPort())) {
                Wire w = new Wire(client,match ? code : Wire.newCode(),true);
                check(match);
                for (int i=1;i<=n;i++) {
                    w.send(Wire.frame(i,270,jpg));
                    FrameReply r=FrameReply.receive(w,i);
                    boolean full=!toggle || i%3!=0;
                    check(r.result.getString("text").equals("图像收到"));
                    check(r.result.getJSONArray("boxes").length()==i%2);
                    check(r.rotation==i%4*90);
                    check((r.image!=null)==full);
                    if(full){
                        check(Arrays.equals(jpg,Arrays.copyOfRange(r.image,12,r.image.length)));
                        BufferedImage decoded=ImageIO.read(new ByteArrayInputStream(r.image,12,r.image.length-12));
                        check(decoded.getWidth()==640 && decoded.getHeight()==480);
                        check(r.width==(r.rotation%180==0?640:480) && r.height==(r.rotation%180==0?480:640));
                    }
                }
            } catch (IOException ex) { if (match) throw ex; }
            check(task.get(10,TimeUnit.SECONDS)==match);
            System.out.println(match ? n+(toggle?" mode-switch":" full JPEG + JSON")+" round trips OK, "+jpg.length+" B per JPEG" : "Mismatched pairing rejected");
        } finally { bg.shutdownNow(); }
    }
    public static void main(String[] args) throws Exception {
        yuv();
        System.out.println("Plane strides, padding, offsets and NV21 order OK");
        Wire.Rate rate = new Wire.Rate();
        double shown = 0;
        for (int i=0;i<=16;i++) shown = rate.tick(10000+i*125);
        check(shown==8.0);
        try { Wire.frame(1,45,new byte[3]); throw new AssertionError(); } catch (IOException expected) {}
        try { Wire.frame(1,0,new byte[Wire.MAX_FRAME]); throw new AssertionError(); } catch (IOException expected) {}
        roundTrip(true,120,false);
        roundTrip(true,15,true);
        rejectBroken();
        roundTrip(false,0,false);
        System.out.println("All desktop tests passed.");
    }
}
