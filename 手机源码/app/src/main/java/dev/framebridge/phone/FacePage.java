package dev.framebridge.phone;

import android.app.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.text.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.text.SimpleDateFormat;
import java.util.concurrent.*;

final class FacePage extends LinearLayout {
    private static final int INK=0xfff4f8fa,DIM=0xffa9c0c0,ACCENT=0xff72e3bf,CARD=0xff17262d,SOFT=0xff243941,RED=0xffffa99e;
    private final Activity owner;
    private final FaceVault store;
    private final boolean queue;
    private final Runnable leave;
    private final LinearLayout rows;
    private final TextView count;
    private final EditText search;
    private final ExecutorService files;
    private boolean busy;
    private final SimpleDateFormat date=new SimpleDateFormat("MM-dd  HH:mm",Locale.ROOT);
    private int dp(int v){return (int)(getResources().getDisplayMetrics().density*v+.5f);}
    private GradientDrawable fill(int color){
        GradientDrawable bg=new GradientDrawable();bg.setCornerRadius(dp(14));bg.setColor(color);return bg;
    }
    private LayoutParams lp(int w,int h,int top){
        LayoutParams p=new LayoutParams(w,h);p.topMargin=dp(top);return p;
    }
    private TextView label(String s,int sp,int color){
        TextView t=new TextView(owner);t.setText(s);t.setTextColor(color);t.setTextSize(sp);return t;
    }
    private Button button(String title,int color, Runnable click){
        Button b=new Button(owner);b.setText(title);b.setTextColor(color);b.setTextSize(14);
        b.setAllCaps(false);b.setBackground(fill(SOFT));b.setOnClickListener(v->{if(!busy)click.run();});
        return b;
    }
    private void note(String msg){Toast.makeText(owner,msg,Toast.LENGTH_LONG).show();}
    private void alert(String msg){
        new AlertDialog.Builder(owner).setTitle("未保存").setMessage(msg).setPositiveButton("知道了",null).show();
    }
    FacePage(Activity a,FaceVault db,boolean pending,ExecutorService io,Runnable exit){
        super(a);owner=a;store=db;queue=pending;leave=exit;files=io;
        setOrientation(VERTICAL);setBackgroundColor(0xff0c1519);
        LinearLayout header=new LinearLayout(a);header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(button("‹  返回",ACCENT,leave),lp(dp(80),dp(44),0));
        count=label("",20,INK);count.setTypeface(Typeface.DEFAULT_BOLD);count.setGravity(Gravity.END);
        header.addView(count,new LayoutParams(0,-2,1));
        addView(header,lp(-1,-2,6));
        String intro=queue?"候选仅保存在本机。核对本人并取得同意后再登记。拒绝会删除该条的照片和特征。":
                "只匹配本机已登记的标签。新增人员请从「待确认」页登记。";
        addView(label(intro,14,DIM),lp(-1,-2,16));
        search=new EditText(owner);
        if(!queue){
            search.setHint("搜索姓名或标签");search.setSingleLine(true);search.setTextSize(16);
            search.setHintTextColor(DIM);search.setBackground(fill(CARD));search.setPadding(dp(14),0,dp(12),0);
            search.setTextColor(INK);search.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            search.addTextChangedListener(new TextWatcher(){
                public void beforeTextChanged(CharSequence s,int a,int b,int c){}
                public void onTextChanged(CharSequence s,int a,int b,int c){}
                public void afterTextChanged(Editable s){refresh();}
            });
            addView(search,lp(-1,dp(48),12));
        }
        ScrollView scroller=new ScrollView(a);rows=new LinearLayout(a);rows.setOrientation(VERTICAL);
        scroller.addView(rows);addView(scroller,new LayoutParams(-1,0,1f));
        if(queue) addView(button("全部拒绝并清空",RED,()->{
            if(store.count(true)>0)confirm("清空待确认队列？","删除全部待确认的照片和特征。已登记的人脸库保持不变。",
                    "全部拒绝",()->save(store::rejectAll,"已清空待确认队列"));
        }),lp(-1,dp(48),10));
        refresh();
    }
    boolean canLeave(){return !busy;}
    private void refresh(){
        rows.removeAllViews();
        List<FaceVault.Row> list=store.list(queue,search.getText().toString());
        count.setText((queue?"待确认  ":"人脸库  ")+list.size());
        if(list.isEmpty()) {
            TextView msg=label(queue?"没有待确认的人脸\n识别结束后，可在这里逐条查看。":
                    (search.length()==0?"人脸库为空\n先开始一轮识别，再到待确认页登记。":"没有匹配的标签"),16,DIM);
            msg.setGravity(Gravity.CENTER);rows.addView(msg,lp(-1,-2,62));return;
        }
        for(FaceVault.Row row:list){
            LinearLayout card=new LinearLayout(owner);card.setOrientation(VERTICAL);card.setBackground(fill(CARD));
            card.setPadding(dp(14),dp(14),dp(14),dp(14));rows.addView(card,lp(-1,-2,14));
            LinearLayout top=new LinearLayout(owner);top.setGravity(Gravity.CENTER_VERTICAL);card.addView(top);
            ImageView photo=new ImageView(owner);photo.setImageBitmap(BitmapFactory.decodeByteArray(row.photo,0,row.photo.length));
            photo.setBackground(fill(SOFT));photo.setClipToOutline(true);photo.setScaleType(ImageView.ScaleType.CENTER_CROP);
            top.addView(photo,lp(dp(76),dp(76),0));
            LinearLayout details=new LinearLayout(owner);details.setOrientation(VERTICAL);details.setPadding(dp(14),0,0,0);
            top.addView(details,new LayoutParams(0,-2,1f));
            TextView name=label(queue?"候选 #"+FaceVault.shortId(row):row.name,18,INK);name.setTypeface(Typeface.DEFAULT_BOLD);
            details.addView(name);
            details.addView(label("采集于 "+date.format(new Date(row.captured)),13,DIM),lp(-1,-2,5));
            if(queue)details.addView(label("会话 "+row.session.substring(0,6),12,DIM),lp(-1,-2,4));
            LinearLayout actions=new LinearLayout(owner);card.addView(actions,lp(-1,dp(44),12));
            Button edit=button(queue?"确认登记":"编辑标签",ACCENT,()->edit(row));
            actions.addView(edit,new LayoutParams(0,-1,1f));
            LayoutParams second=new LayoutParams(0,-1,1f);second.leftMargin=dp(10);
            actions.addView(button(queue?"拒绝":"删除",RED,()->confirm(queue?"拒绝这条候选？":"删除「"+row.name+"」？",
                    "该条的照片和特征将从本机移除。",queue?"拒绝":"删除",
                    ()->save(()->store.remove(queue,row.id),"已移除"))),second);
        }
    }
    private void confirm(String title,String message,String positive,Runnable yes){
        new AlertDialog.Builder(owner).setTitle(title).setMessage(message)
            .setNegativeButton("取消",null).setPositiveButton(positive,(d,i)->yes.run()).show();
    }
    private void edit(FaceVault.Row row){
        if(queue){String why=store.conflict(row);if(why!=null){alert(why);return;}}
        EditText field=new EditText(owner);field.setHint("姓名或自定义标签");field.setSingleLine(true);
        field.setText(row.name);field.selectAll();
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(24)});
        field.setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        field.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        AlertDialog d=new AlertDialog.Builder(owner).setTitle(queue?"登记候选 #"+FaceVault.shortId(row):"编辑标签")
                .setMessage(queue?"确认已获得本人同意。照片与特征将加密保存在本机。":"更改后，下次识别将显示新标签。")
                .setView(field).setPositiveButton(queue?"同意并登记":"保存",null).setNegativeButton("取消",null).create();
        d.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();field.requestFocus();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String n=field.getText().toString().trim();
            if(n.isEmpty()){field.setError("标签不能为空");return;}
            d.dismiss();
            save(()->{if(queue)store.approve(row.id,n);else store.rename(row.id,n);},queue?"已登记，下次识别生效":"已更新标签");
        });
    }
    interface Change {void apply()throws Exception;}
    private void save(Change c,String message) {
        if(busy)return;busy=true;
        files.execute(()->{
            String error=null;
            try{c.apply();}catch(Exception e){error=(e instanceof IllegalArgumentException||e instanceof IllegalStateException)?
                    e.getMessage():"无法更新本地记录，请检查存储空间。";}
            final String reason=error;
            owner.runOnUiThread(()->{
                busy=false;
                if(owner.isDestroyed()||!isAttachedToWindow())return;
                if(reason!=null)alert(reason);else note(message);
                refresh();
            });
        });
    }
}
