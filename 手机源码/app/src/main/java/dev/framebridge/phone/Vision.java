package dev.framebridge.phone;

import ai.onnxruntime.*;
import java.nio.*;
import java.util.*;

/** YuNet + SFace. Identical code on the phone and in the desktop regression test. */
final class Vision implements AutoCloseable {
    static final int SIDE=640, FACE=112, MAX=5;
    static final float DETECT=.78f;
    private static final float[] CANON={38.2946f,51.6963f,73.5318f,51.5014f,56.0252f,71.7366f,41.5493f,92.3655f,70.7299f,92.2041f};
    private final OrtEnvironment env=OrtEnvironment.getEnvironment();
    private final OrtSession detect, embed;
    private final FloatBuffer image=storage(SIDE), chip=storage(FACE);
    private final float[] planes=new float[SIDE*SIDE*3];
    static FloatBuffer storage(int side) {
        return ByteBuffer.allocateDirect(side*side*12).order(ByteOrder.nativeOrder()).asFloatBuffer();
    }
    Vision(String detector,String feature) throws Exception {
        try(OrtSession.SessionOptions opt=new OrtSession.SessionOptions()){
            opt.setIntraOpNumThreads(3); opt.setInterOpNumThreads(1);
            opt.setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR);
            opt.addConfigEntry("session.intra_op.allow_spinning","0");
            detect=env.createSession(detector,opt);
            try { embed=env.createSession(feature,opt); }
            catch (Exception ex) { detect.close(); throw ex; }
        }
    }
    public void close() throws OrtException { try {detect.close();} finally {embed.close();} }
    static final class Face {
        float x,y,r,b,score;
        float[] landmarks=new float[10], vector;
        int[] crop;
        float area(){return (r-x)*(b-y);}
        float iou(Face q){
            float a=Math.max(0,Math.min(r,q.r)-Math.max(x,q.x))*Math.max(0,Math.min(b,q.b)-Math.max(y,q.y));
            return a/(area()+q.area()-a);
        }
    }
    static FloatBuffer out(OrtSession.Result res,String key) {
        return ((OnnxTensor)res.get(key).get()).getFloatBuffer();
    }
    List<Face> infer(int[] pixels,int w,int h) throws Exception {
        if(w<1||h<1||pixels.length<w*h) throw new IllegalArgumentException();
        float scale=SIDE/(float)Math.max(w,h);
        int sw=Math.min(SIDE,Math.round(w*scale)),sh=Math.min(SIDE,Math.round(h*scale));
        int dx=(SIDE-sw)/2,dy=(SIDE-sh)/2,N=SIDE*SIDE;
        Arrays.fill(planes,0f);
        for(int y=0;y<sh;y++) {
            int row=Math.min(h-1,(int)((y+.5f)/scale))*w;
            int idx=(dy+y)*SIDE+dx;
            for (int x=0;x<sw;x++,idx++){
                int c=pixels[row+Math.min(w-1,(int)((x+.5f)/scale))];
                planes[idx]=c&255; planes[idx+N]=(c>>>8)&255; planes[idx+N*2]=(c>>>16)&255;
            }
        }
        image.clear(); image.put(planes); image.flip();
        ArrayList<Face> proposals=new ArrayList<>(), keep=new ArrayList<>();
        try(OnnxTensor tensor=OnnxTensor.createTensor(env,image,new long[]{1,3,SIDE,SIDE});
            OrtSession.Result res=detect.run(Collections.singletonMap("input",tensor))) {
            for(int stride:new int[]{8,16,32}){
                FloatBuffer cls=out(res,"cls_"+stride), obj=out(res,"obj_"+stride),
                    box=out(res,"bbox_"+stride), pts=out(res,"kps_"+stride);
                int side=SIDE/stride;
                for(int i=0;i<side*side;i++){
                    float p=Math.min(1f,cls.get(i))*Math.min(1f,obj.get(i));
                    if(!(p>=DETECT*DETECT))continue;
                    int gx=i%side,gy=i/side;
                    float cx=((gx+box.get(4*i))*stride-dx)/scale,cy=((gy+box.get(4*i+1))*stride-dy)/scale;
                    float rw=(float)Math.exp(box.get(4*i+2))*stride/(2*scale);
                    float rh=(float)Math.exp(box.get(4*i+3))*stride/(2*scale);
                    Face f=new Face(); f.score=(float)Math.sqrt(p);
                    f.x=Math.max(0,cx-rw);f.y=Math.max(0,cy-rh);f.r=Math.min(w,cx+rw);f.b=Math.min(h,cy+rh);
                    if(f.r-f.x<36||f.b-f.y<36)continue;
                    for(int j=0;j<10;j+=2) {
                        f.landmarks[j]=((pts.get(10*i+j)+gx)*stride-dx)/scale;
                        f.landmarks[j+1]=((pts.get(10*i+j+1)+gy)*stride-dy)/scale;
                    }
                    proposals.add(f);
                }
            }
        }
        proposals.sort((a,b)->Float.compare(b.score,a.score));
        outer: for(Face f:proposals){
            for(Face existing:keep)if(f.iou(existing)>.30f)continue outer;
            f.crop=align(pixels,w,h,f.landmarks);
            if(f.crop==null) continue;
            f.vector=encode(f.crop); keep.add(f);
            if(keep.size()==MAX) break;
        }
        return keep;
    }
    // Least-squares similarity fit to the five eye/nose/mouth landmarks, inverse bilinear warp.
    static int[] align(int[] rgb,int w,int h,float[] points) {
        double x=0,y=0,u=0,v=0;
        for(int j=0;j<10;j+=2){x+=points[j];y+=points[j+1];u+=CANON[j];v+=CANON[j+1];}
        x/=5;y/=5;u/=5;v/=5;
        double a=0,b=0,d=0;
        for(int j=0;j<10;j+=2){
            double sx=points[j]-x,sy=points[j+1]-y,tx=CANON[j]-u,ty=CANON[j+1]-v;
            a+=sx*tx+sy*ty; b+=sx*ty-sy*tx;d+=sx*sx+sy*sy;
        }
        double den=a*a+b*b;
        if(!(den>1) || d<50)return null;
        a*=d/den;b*=d/den;
        int[] crop=new int[FACE*FACE];
        for(int j=0;j<FACE;j++)for(int i=0;i<FACE;i++){
            double px=x+a*(i-u)+b*(j-v), py=y-b*(i-u)+a*(j-v);
            int color=0xff000000;
            if(px>=0&&py>=0&&px<w-1&&py<h-1) {
                int ix=(int)px,iy=(int)py, k=iy*w+ix;
                float fx=(float)px-ix,fy=(float)py-iy;
                for(int off=0;off<24;off+=8){
                    float top=((rgb[k]>>>off)&255)*(1-fx)+((rgb[k+1]>>>off)&255)*fx;
                    float bot=((rgb[k+w]>>>off)&255)*(1-fx)+((rgb[k+w+1]>>>off)&255)*fx;
                    color |= Math.round(top*(1-fy)+bot*fy)<<off;
                }
            }
            crop[j*FACE+i]=color;
        }
        return crop;
    }
    float[] encode(int[] crop) throws Exception {
        chip.clear();
        for(int shift=16;shift>=0;shift-=8)for(int pixel:crop)chip.put((pixel>>>shift)&255);
        chip.flip();
        try(OnnxTensor t=OnnxTensor.createTensor(env,chip,new long[]{1,3,FACE,FACE});
            OrtSession.Result result=embed.run(Collections.singletonMap("data",t))){
            FloatBuffer out=out(result,"fc1");
            if(out.remaining()!=128)throw new IllegalStateException("SFace 维数不符");
            float[] v=new float[128]; out.get(v);
            double n=0;for(float value:v)n+=value*value;
            if(!Double.isFinite(n)||n<1e-12)throw new IllegalArgumentException("特征无效");
            float mul=(float)(1/Math.sqrt(n));for(int i=0;i<v.length;i++)v[i]*=mul;
            return v;
        }
    }
}
