package dev.framebridge;

import android.content.Context;
import android.graphics.*;
import android.os.SystemClock;
import android.view.View;
import org.json.*;

/** Draw a matched frame and its boxes in a single coordinate system. */
public final class BoxView extends View {
    private final boolean lens;
    private final Paint line=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bg=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint image=new Paint(Paint.FILTER_BITMAP_FLAG);
    private Bitmap picture;
    private int width,height;
    private String summary="";
    private JSONArray boxes;
    private long deadline;
    private final Runnable expire=()->{if(SystemClock.elapsedRealtime()>=deadline)clear();};
    public BoxView(Context ctx,boolean glasses){
        super(ctx);lens=glasses;
        float scale=glasses?1:getResources().getDisplayMetrics().density;
        line.setColor(glasses?0xff00ff00:0xff63ffcd);line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth((glasses?3:2)*scale);
        label.setColor(line.getColor());label.setTextSize((glasses?23:14)*scale);
        label.setTypeface(Typeface.DEFAULT_BOLD);bg.setColor(0xd9000e09);
        if(glasses){
            image.setColorFilter(new ColorMatrixColorFilter(new float[]{
                0,0,0,0,0, .12f,.27f,.05f,0,0, 0,0,0,0,0, 0,0,0,1,0}));
        }
        setVisibility(GONE);
    }
    public void show(Bitmap bmp,int w,int h,JSONArray data,String text){
        picture=bmp; width=w; height=h;boxes=data;summary=text;
        setVisibility(VISIBLE);deadline=SystemClock.elapsedRealtime()+800;
        removeCallbacks(expire);postDelayed(expire,810);invalidate();
    }
    public void clear(){
        removeCallbacks(expire);picture=null;boxes=null;summary="";
        setVisibility(GONE);invalidate();
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);
        if(width<=0||height<=0||SystemClock.elapsedRealtime()>deadline)return;
        if(lens)c.drawColor(Color.BLACK);
        float s=Math.min(getWidth()/(float)width,getHeight()/(float)height);
        float w=width*s,h=height*s,x=(getWidth()-w)*.5f,y=(getHeight()-h)*.5f;
        if(picture!=null)c.drawBitmap(picture,null,new RectF(x,y,x+w,y+h),image);
        if(boxes!=null)for(int i=0;i<boxes.length();i++){
            JSONObject item=boxes.optJSONObject(i);
            if(item==null)continue;
            JSONArray p=item.optJSONArray("xyxy"); if(p==null||p.length()!=4)continue;
            float l=x+(float)p.optDouble(0)*w,t=y+(float)p.optDouble(1)*h;
            float r=x+(float)p.optDouble(2)*w,b=y+(float)p.optDouble(3)*h;
            if(!(l>=x&&r<=x+w+.01&&t>=y&&b<=y+h+.01&&r>l&&b>t))continue;
            String name=item.optString("label","");if(name.isEmpty())continue;
            c.drawRect(l,t,r,b,line);
            float font=label.getTextSize(),pad=font*.28f;
            String cut=android.text.TextUtils.ellipsize(name,new android.text.TextPaint(label),
                    getWidth()*.75f,android.text.TextUtils.TruncateAt.END).toString();
            float tw=label.measureText(cut)+pad*2;
            float left=Math.max(0,Math.min(l,getWidth()-tw));
            float base=t>font*1.6f?t-pad*1.5f:Math.min(getHeight()-pad,t+font*1.1f);
            c.drawRect(left,base-font,left+tw,base+pad,bg);c.drawText(cut,left+pad,base,label);
        }
        if(lens&&!summary.isEmpty()){
            float base=getHeight()-24;
            c.drawRect(14,base-26,Math.min(getWidth()-8,32+label.measureText(summary)),base+7,bg);
            c.drawText(summary,22,base,label);
        }
    }
}
