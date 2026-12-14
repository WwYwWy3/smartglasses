package dev.framebridge.phone;
import javax.crypto.*;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.file.*;
import java.util.*;

public class FaceTest {
    static void check(boolean v){if(!v)throw new AssertionError();}
    interface Action{void go()throws Exception;}
    static void blocked(Action fn)throws Exception{try{fn.go();throw new AssertionError("should block");}catch(IllegalStateException|IllegalArgumentException ok){}}
    static float[] basis(int i){float[] v=new float[128]; v[i]=1;return v;}
    static float[] variant(float level){float[] v=basis(0);v[0]=level;v[1]=(float)Math.sqrt(1-level*level);return v;}
    static byte[] chip(){return new byte[]{5,7,2,9};}
    static List<Vision.Face> detect(Vision engine,BufferedImage b)throws Exception{
        int w=b.getWidth(), h=b.getHeight();
        return engine.infer(b.getRGB(0,0,w,h,null,0,w),w,h);
    }
    public static void main(String[] args)throws Exception{
        File root=Files.createTempDirectory(new File(".").toPath(),"test-vault-").toFile();
        SecretKey key=KeyGenerator.getInstance("AES").generateKey();
        FaceVault db=new FaceVault(root,key);
        String s=db.begin();
        check(db.stage(s,basis(0),1,FaceTest::chip));
        check(!db.stage(s,variant(.9f),1,FaceTest::chip));
        check(db.stage(s,variant(.46f),1,FaceTest::chip));
        List<FaceVault.Row> pending=db.list(true,"");
        String a=pending.stream().filter(r->r.embedding[0]==1).findFirst().get().id;
        String b=pending.stream().filter(r->!r.id.equals(a)).findFirst().get().id;
        blocked(()->db.approve(a,"测试"));
        blocked(()->db.remove(true,a));
        check(db.count(false)==0);db.finish(s);
        blocked(()->db.stage(s,basis(1),1,FaceTest::chip));
        blocked(()->db.approve(a,"测试"));
        db.remove(true,b);db.approve(a,"测试");check(db.count(true)==0);
        db.rename(a,"case-B");
        String q=db.begin();check(db.stage(q,variant(.45f),1,FaceTest::chip));
        check(!db.stage(q,variant(.75f),1,FaceTest::chip));
        db.finish(q);
        FaceVault reload=new FaceVault(root,key);check(reload.list(false,"case-b").size()==1&&reload.count(true)==1);
        blocked(()->reload.approve(reload.list(true,"").get(0).id,"conflict"));
        reload.rejectAll();reload.remove(false,a);
        check(new FaceVault(root,key).count(true)==0 && new FaceVault(root,key).count(false)==0);
        System.out.println("PASS: phase gate, repeated frames, queue/registry conflicts, review, rename, search, restart, reject and delete");
        if(args.length<3)return;
        try(Vision vision=new Vision(args[0]+"/yunet.onnx",args[0]+"/sface.onnx")){
            BufferedImage im=ImageIO.read(new File(args[1]));
            List<Vision.Face> faces=detect(vision,im);
            check(faces.size()==1);Vision.Face f=faces.get(0);
            check(f.vector.length==128&&f.crop.length==12544);
            check(detect(vision,new BufferedImage(640,480,1)).size()==0);
            String sid=db.begin();
            db.stage(sid,f.vector,f.score,FaceTest::chip); db.finish(sid);
            String id=db.list(true,"").get(0).id;db.approve(id,"Sample");
            FaceVault reloaded=new FaceVault(root,key);
            BufferedImage v=new BufferedImage(480,640,1);
            v.createGraphics().drawImage(im,5,36,470,470,null);
            ByteArrayOutputStream bout=new ByteArrayOutputStream();ImageIO.write(v,"jpeg",bout);
            BufferedImage jpg=ImageIO.read(new ByteArrayInputStream(bout.toByteArray()));
            Vision.Face repeat=detect(vision,jpg).get(0);
            FaceVault.Match m=reloaded.match(repeat.vector);
            check(m!=null&&m.row.id.equals(id));
            System.out.printf(Locale.ROOT,"PASS: 1 face, 128D, blank no detections, rescaled JPEG match %.4f%n",m.score);
            BufferedImage another=ImageIO.read(new File(args[2]));
            List<Vision.Face> other=detect(vision,another);
            if(other.size()==0){BufferedImage larger=new BufferedImage(640,640,1);
                larger.createGraphics().drawImage(another,0,0,640,640,155,25,355,225,null);
                other=detect(vision,larger);}
            System.out.println("Second sample detections "+other.size());
            check(!other.isEmpty());check(reloaded.match(other.get(0).vector)==null);
            System.out.printf(Locale.ROOT,"PASS: unknown rejected, cosine %.4f%n",FaceVault.similarity(other.get(0).vector,f.vector));
            BufferedImage duo=new BufferedImage(640,480,1);duo.createGraphics().drawImage(im,0,0,320,320,null);
            duo.createGraphics().drawImage(im,320,0,320,320,null);
            check(detect(vision,duo).size()==2);
            System.out.println("PASS: two faces");
            db.remove(false,id);
        }
    }
}
