package dev.framebridge.phone;

import android.content.Context;
import android.graphics.*;
import android.security.keystore.*;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import java.io.*;
import java.nio.file.*;
import org.json.*;

final class FrameProcessor {
    private static final String ALIAS="local-faces-sface-1";
    private Vision model;
    private int[] pixels;
    private volatile FaceVault vault;
    private static FaceVault single;
    private String session;
    private boolean closing;
    private int framesInFlight;
    private volatile boolean previewOnLens=true;

    private static synchronized FaceVault open(Context ctx)throws Exception {
        if(single!=null)return single;
        KeyStore ks=KeyStore.getInstance("AndroidKeyStore");ks.load(null);
        if(!ks.containsAlias(ALIAS)){
            KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
            g.init(new KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                     .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                     .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());g.generateKey();
        }
        SecretKey key=(SecretKey)ks.getKey(ALIAS,null);
        single=new FaceVault(new File(ctx.getNoBackupFilesDir(),"local-faces"),key);
        return single;
    }
    private File modelFile(Context ctx,String name,int size)throws Exception{
        File result=new File(ctx.getNoBackupFilesDir(),"v3-"+name);
        if(result.length()!=size) {
            File tmp=new File(result.getPath()+".part");
            try(InputStream is=ctx.getAssets().open(name);FileOutputStream out=new FileOutputStream(tmp)){
                byte[] buf=new byte[65536];int n;while((n=is.read(buf))!=-1)out.write(buf,0,n);
            }
            if(tmp.length()!=size)throw new IOException("模型文件大小错误");
            Files.move(tmp.toPath(),result.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        }
        return result;
    }
    void init(Context ctx)throws Exception{
        vault=open(ctx);
        model=new Vision(modelFile(ctx,"yunet.onnx",232589).getPath(),modelFile(ctx,"sface.onnx",38696353).getPath());
    }
    FaceVault vault(){return vault;}
    synchronized boolean live(){return session!=null;}
    synchronized boolean ending(){return closing;}
    synchronized void start(){
        if(session!=null||model==null)throw new IllegalStateException("模型尚未就绪");
        session=vault.begin(); closing=false;
    }
    synchronized void end(){
        if(session==null)return;
        closing=true;
        if(framesInFlight==0){vault.finish(session);session=null;closing=false;}
    }
    void close(){end();try{if(model!=null)model.close();}catch(Exception ignored){}}
    boolean lensPreview(){return previewOnLens;}
    boolean toggleView(){previewOnLens=!previewOnLens;return previewOnLens;}
    private static byte[] crop(int[] data)throws Exception{
        Bitmap face=Bitmap.createBitmap(data,112,112,Bitmap.Config.ARGB_8888);
        try(ByteArrayOutputStream buf=new ByteArrayOutputStream()){
            if(!face.compress(Bitmap.CompressFormat.JPEG,85,buf))throw new IOException("生成缩略图失败");
            return buf.toByteArray();
        }finally{face.recycle();}
    }
    private static double rounded(double x){return Math.round(x*10000)/10000.0;}
    JSONObject process(Bitmap upright)throws Exception {
        String batch;
        synchronized(this){
            batch=closing?null:session;
            if(batch!=null)framesInFlight++;
        }
        JSONObject data=new JSONObject().put("preview",previewOnLens);
        JSONArray boxes=new JSONArray();data.put("boxes",boxes);
        if(batch==null)return data.put("mode","preview").put("text","仅预览");
        try{
            int w=upright.getWidth(),h=upright.getHeight();
            if(pixels==null||pixels.length!=w*h)pixels=new int[w*h];
            upright.getPixels(pixels,0,w,0,0,w,h);
            List<Vision.Face> faces=model.infer(pixels,w,h);
            for(Vision.Face f:faces){
                FaceVault.Match match=vault.match(f.vector);
                if(match==null){
                    vault.stage(batch,f.vector,f.score,()->crop(f.crop));
                    continue;
                }
                boxes.put(new JSONObject().put("label",match.row.name).put("similarity",rounded(match.score))
                        .put("xyxy",new JSONArray().put(rounded(f.x/w)).put(rounded(f.y/h))
                            .put(rounded(f.r/w)).put(rounded(f.b/h))));
            }
            return data.put("mode","recognize").put("text",boxes.length()>0?"匹配 "+boxes.length()+" 人":"识别中");
        }finally{
            synchronized(this){
                framesInFlight--;
                if(closing)end();
            }
        }
    }
}
