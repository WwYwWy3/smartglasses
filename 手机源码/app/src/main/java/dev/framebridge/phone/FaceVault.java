package dev.framebridge.phone;

import java.io.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;

/** One authenticated file per person. The two directories have separate authenticated purposes.
 *  All operations are serialized. Inference never mutates the enrolled directory. */
final class FaceVault {
    static final int DIM=128, LIMIT=80;
    static final float IDENTIFY=.50f, MARGIN=.045f, DUP=.43f, MERGE=.57f;
    static final class Row {
        final String id, session, name;
        final float[] embedding;
        final byte[] photo;
        final long captured;
        final float quality;
        Row(String id,String session,String name,float[] v,byte[] jpg,long ms,float quality){
            this.id=id;this.session=session;this.name=name;this.embedding=v;this.photo=jpg;
            this.captured=ms;this.quality=quality;
        }
        Row named(String s){return new Row(id,session,s,embedding,photo,captured,quality);}
    }
    static final class Match {
        final Row row;
        final float score;
        Match(Row r,float s){row=r;score=s;}
    }
    private final Map<String,Row> registered=new LinkedHashMap<>(),pending=new LinkedHashMap<>();
    private final File peopleDir,reviewDir;
    private final SecretKey key;
    private String live;
    FaceVault(File root,SecretKey key)throws Exception {
        this.key=key;
        peopleDir=new File(root,"people");reviewDir=new File(root,"inbox");
        load(peopleDir,registered);load(reviewDir,pending);
        // If the app stopped between the two file operations of an approved promotion,
        // the already-persisted enrolled copy is authoritative.
        for(String id:new ArrayList<>(pending.keySet())) if(registered.containsKey(id)) remove(true,id);
    }
    private void load(File dir,Map<String,Row> table)throws Exception {
        Files.createDirectories(dir.toPath());
        File[] files=dir.listFiles();
        if(files==null)throw new IOException("无法读取本地目录");
        for(File file:files){
            if(file.getName().endsWith(".part")){Files.deleteIfExists(file.toPath());continue;}
            if(!file.getName().endsWith(".face"))continue;
            if(file.length()>150000||file.length()<32)throw new IOException("人脸记录损坏");
            String id=file.getName().replace(".face","");
            Row r=read(file,id);
            if((dir==peopleDir)==r.name.isEmpty())throw new IOException("记录分区不符");
            table.put(id,r);
        }
    }
    static float similarity(float[] a,float[] b){
        double sum=0;
        for(int i=0;i<DIM;i++)sum+=a[i]*b[i];
        return (float)Math.max(-1,Math.min(1,sum));
    }
    private static void validate(float[] v) {
        if(v.length!=DIM)throw new IllegalArgumentException("特征维度错误");
        double norm=0; for(float x:v) norm+=x*x;
        if(!(Math.abs(norm-1)<.002))throw new IllegalArgumentException("特征未归一化");
    }
    private byte[] aad(File dir,String id){
        return ("FB3/SFace2021dec/"+dir.getName()+"/"+id).getBytes(StandardCharsets.UTF_8);
    }
    private Row read(File file,String id)throws Exception{
        byte[] raw=Files.readAllBytes(file.toPath());
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,raw,0,12));
        c.updateAAD(aad(file.getParentFile(),id));
        try(DataInputStream in=new DataInputStream(new ByteArrayInputStream(c.doFinal(raw,12,raw.length-12)))){
            if(in.readInt()!=0x46423301)throw new IOException("不支持的人脸库版本");
            String session=in.readUTF(),name=in.readUTF();
            long time=in.readLong();float quality=in.readFloat();
            float[] v=new float[DIM];for(int i=0;i<v.length;i++)v[i]=in.readFloat();validate(v);
            int n=in.readInt(); if(n<=0||n>131072||n!=in.available())throw new IOException("缩略图长度错误");
            byte[] crop=new byte[n];in.readFully(crop);
            return new Row(id,session,name,v,crop,time,quality);
        }
    }
    private void save(boolean queue,Row r)throws Exception {
        if(r.photo.length==0||r.photo.length>131072)throw new IOException("缩略图无效");
        File dir=queue?reviewDir:peopleDir;
        File tmp=new File(dir,r.id+".part"), dst=new File(dir,r.id+".face");
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        try(DataOutputStream out=new DataOutputStream(buf)){
            out.writeInt(0x46423301);out.writeUTF(r.session);out.writeUTF(r.name);out.writeLong(r.captured);out.writeFloat(r.quality);
            for(float x:r.embedding)out.writeFloat(x);
            out.writeInt(r.photo.length);out.write(r.photo);
        }
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key);c.updateAAD(aad(dir,r.id));
        if(c.getIV().length!=12)throw new IOException("IV 长度错误");
        try {
            try(FileOutputStream out=new FileOutputStream(tmp)){
                out.write(c.getIV());out.write(c.doFinal(buf.toByteArray()));out.getFD().sync();
            }
            Files.move(tmp.toPath(),dst.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            (queue?pending:registered).put(r.id,r);
        } finally {Files.deleteIfExists(tmp.toPath());}
    }
    synchronized String begin(){
        if(live!=null)throw new IllegalStateException("已有会话");
        live=UUID.randomUUID().toString();return live;
    }
    synchronized void finish(String sid){ if(sid!=null&&sid.equals(live))live=null; }
    synchronized boolean running(){return live!=null;}
    private void ensureIdle(){ if(live!=null)throw new IllegalStateException("请先结束识别"); }
    synchronized List<Row> list(boolean queue,String query){
        List<Row> out=new ArrayList<>();
        for(Row r:(queue?pending:registered).values())if(r.name.toLowerCase(Locale.ROOT).contains(query.trim().toLowerCase(Locale.ROOT)))out.add(r);
        out.sort((a,b)->Long.compare(b.captured,a.captured)); return out;
    }
    synchronized int count(boolean queue){return (queue?pending:registered).size();}
    private static Match nearest(Collection<Row> set,float[] vec,String exclude){
        Row found=null;float best=-2;
        for(Row r:set)if(!r.id.equals(exclude)){
            float sim=similarity(vec,r.embedding);
            if(sim>best){best=sim;found=r;}
        }
        return new Match(found,best);
    }
    synchronized Match match(float[] v){
        validate(v);
        Match top=nearest(registered.values(),v,"");
        if(top.score<IDENTIFY||top.score-nearest(registered.values(),v,top.row.id).score<MARGIN)return null;
        return top;
    }
    interface Crop {byte[] get() throws Exception;}
    synchronized boolean stage(String sid,float[] v,float quality,Crop photo)throws Exception{
        if(live==null||!live.equals(sid))throw new IllegalStateException("会话已结束");
        if(match(v)!=null)return false;
        Match m=nearest(pending.values(),v,"");
        // Do not overwrite samples retained from an earlier session.
        if(m.score>=MERGE)return false;
        if(pending.size()>=LIMIT)return false;
        save(true,new Row(UUID.randomUUID().toString(),sid,"",v.clone(),photo.get(),System.currentTimeMillis(),quality));
        return true;
    }
    static String shortId(Row r){return r.id.substring(0,6);}
    synchronized String conflict(Row row){
        Match known=nearest(registered.values(),row.embedding,"");
        if(known.score>=DUP)return String.format(Locale.ROOT,"与已登记的「%s」相似度 %.3f，已阻止重复入库。",known.row.name,known.score);
        Match other=nearest(pending.values(),row.embedding,row.id);
        if(other.score>=DUP)return String.format(Locale.ROOT,"与待确认 #%s 相似度 %.3f。请核对并拒绝重复项，再登记保留项。",shortId(other.row),other.score);
        return null;
    }
    private String validName(String s,String id) {
        String name=s.trim();
        if(name.isEmpty()||name.length()>24||name.matches("(?s).*\\p{Cc}.*"))throw new IllegalArgumentException("请输入 1 至 24 个字符的单行标签");
        for(Row r:registered.values()) if(!r.id.equals(id)&&r.name.equalsIgnoreCase(name))
            throw new IllegalArgumentException("标签已存在，请加上区分信息");
        return name;
    }
    synchronized void approve(String id,String name)throws Exception{
        ensureIdle();Row r=pending.get(id);
        if(r==null)throw new IllegalArgumentException("待确认条目已移除");
        String why=conflict(r);
        if(why!=null)throw new IllegalArgumentException(why);
        save(false,r.named(validName(name,id)));remove(true,id);
    }
    synchronized void rename(String id,String name)throws Exception{
        ensureIdle(); Row r=registered.get(id);
        if(r==null)throw new IllegalArgumentException("条目已移除");
        save(false,r.named(validName(name,id)));
    }
    synchronized void remove(boolean queue,String id)throws Exception{
        ensureIdle(); Map<String,Row> table=queue?pending:registered;
        if(!table.containsKey(id))return;
        Files.deleteIfExists(new File(queue?reviewDir:peopleDir,id+".face").toPath());table.remove(id);
    }
    synchronized void rejectAll()throws Exception{
        ensureIdle(); for(String id:new ArrayList<>(pending.keySet()))remove(true,id);
    }
}
