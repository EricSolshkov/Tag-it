package app.tagit;

import android.app.*;
import android.content.*;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.view.*;
import android.widget.*;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

public final class MainActivity extends Activity {
    private final int INK=0xff212328, BLUE=0xff244edb, GREY=0xff686b70, PAPER=0xfffffefa,
            BG=0xfff8f6ef, LINE=0xffdeded6, LIGHT=0xffedf1ff, ALERT=0xffa84324;
    private final int PICK=72;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ArrayDeque<Uri> incoming=new ArrayDeque<>();
    private final Runnable persist=()->saveNote();
    private final String[] dimensions={"画面类型","景别","造型","轮廓","线宽","明暗塑造","表面质感",
            "色温","饱和度","明度","光照","视觉重点"};
    private Draft draft;
    private Pairing peer;
    private ScrollView scroll;
    private LinearLayout page;
    private TextView status,caption;
    private Button upload,browse,setup,choose;
    private EditText note;
    private boolean busy;
    private int previewTicket;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try { peer=Vault.read(this); } catch(Exception e) { toast("连接信息无法解密，请重新配对"); }
        scroll=new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        scroll.setClipToPadding(false);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR|View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
        if(Build.VERSION.SDK_INT>=35) {
            scroll.setOnApplyWindowInsetsListener((v,w)->{
                Insets x=w.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout()|WindowInsets.Type.ime());
                v.setPadding(x.left,x.top,x.right,x.bottom);
                return w;
            });
            scroll.setClipToPadding(true);
        }
        page=column();
        scroll.addView(page,new FrameLayout.LayoutParams(-1,-2));
        setContentView(scroll);
        List<Draft> all=Draft.list(this);
        String latest=getPreferences(0).getString("latest","");
        if(!all.isEmpty()) draft=all.get(0);
        for(Draft d:all) if(d.folder.getName().equals(latest)) draft=d;
        show();
        if(state==null) receive(getIntent());
    }
    @Override protected void onPause() { saveNote(); super.onPause(); }
    @Override protected void onDestroy() { ui.removeCallbacksAndMessages(null);worker.shutdownNow();super.onDestroy(); }
    @Override protected void onNewIntent(Intent intent) { super.onNewIntent(intent);receive(intent); }
    private void receive(Intent intent) {
        if(!Intent.ACTION_SEND.equals(intent.getAction()) || intent.getType()==null
                || !intent.getType().startsWith("image/")) return;
        try {
            Object uri=intent.getParcelableExtra(Intent.EXTRA_STREAM);
            ClipData clip=intent.getClipData();
            if(!(uri instanceof Uri) && clip!=null && clip.getItemCount()==1) uri=clip.getItemAt(0).getUri();
            if(uri instanceof Uri) importUri((Uri)uri);
            else toast("请分享单张图片，不支持网页链接");
        } catch(RuntimeException e) {toast("无法读取分享的图片");}
        setIntent(new Intent(this,MainActivity.class));
    }
    private void pick() {
        Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*");
        try {startActivityForResult(i,PICK);}
        catch(ActivityNotFoundException e) {toast("请从系统相册分享一张图片到 Tag-it");}
    }
    @Override protected void onActivityResult(int req,int result,Intent data) {
        super.onActivityResult(req,result,data);
        if(req==PICK && result==RESULT_OK && data!=null && data.getData()!=null) importUri(data.getData());
    }
    private void importUri(Uri uri) {
        if(!"content".equals(uri.getScheme())) {toast("请从相册或文件管理器中分享图片");return;}
        if(incoming.size()>=8){toast("还有图片正在保存，请稍后再试");return;}
        incoming.add(uri);
        nextImport();
    }
    private void nextImport() {
        if(busy||incoming.isEmpty()||isDestroyed()||!saveNote()) return;
        Uri uri=incoming.remove();
        working(true,"正在保存到本机…");
        worker.execute(()->{
            try {
                Draft saved=Draft.capture(getApplicationContext(),uri);
                ui.post(()->{
                    if(!isDestroyed()) {busy=false;draft=saved;show();nextImport();}
                });
            } catch(Exception e) { fail("导入失败。请检查格式、大小和读取权限，或换一张图片。"); }
        });
    }
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
    private int dp(int n){return Math.round(getResources().getDisplayMetrics().density*n);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private GradientDrawable tile(int fill,int border,int r){
        GradientDrawable d=new GradientDrawable();d.setColor(fill);d.setCornerRadius(dp(r));
        if(border!=0)d.setStroke(dp(1),border);
        return d;
    }
    private void add(LinearLayout parent,View v,int gap){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);lp.topMargin=dp(gap);parent.addView(v,lp);
    }
    private void stretch(LinearLayout parent,View v,int gap){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.leftMargin=dp(gap);parent.addView(v,lp);
    }
    private TextView text(String value,int size,int color,boolean bold){
        TextView v=new TextView(this);v.setText(value);v.setTextSize(size);v.setTextColor(color);
        v.setTypeface(Typeface.create("sans-serif",bold?Typeface.BOLD:Typeface.NORMAL));
        v.setLineSpacing(0,1.08f);return v;
    }
    private Button button(String title,boolean primary,View.OnClickListener click) {
        Button b=new Button(this);b.setText(title);b.setTextSize(14);b.setAllCaps(false);
        b.setTextColor(primary?Color.WHITE:INK);b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setMinWidth(0);b.setMinimumWidth(0);b.setMinimumHeight(dp(48));b.setMinHeight(dp(48));
        b.setPadding(dp(12),dp(8),dp(12),dp(8));
        b.setBackground(tile(primary?BLUE:PAPER,primary?0:LINE,13));
        b.setOnClickListener(click);
        return b;
    }
    private LinearLayout panel(){
        LinearLayout l=column();l.setPadding(dp(16),dp(16),dp(16),dp(16));l.setBackground(tile(PAPER,LINE,18));return l;
    }
    private EditText field(String prompt){
        EditText e=new EditText(this);e.setHint(prompt);e.setTextColor(INK);e.setHintTextColor(GREY);
        e.setTextSize(16);e.setBackground(tile(0xfffafaf6,LINE,12));e.setPadding(dp(14),dp(12),dp(14),dp(12));
        e.setSaveEnabled(false);
        return e;
    }
    private void show(){
        previewTicket++;
        page.removeAllViews();note=null;upload=null;
        int side=Math.max(dp(18),(getResources().getDisplayMetrics().widthPixels-dp(630))/2);
        page.setPadding(side,dp(16),side,dp(36));
        LinearLayout header=row();
        ImageView badge=new ImageView(this);badge.setImageResource(R.drawable.tag);
        header.addView(badge,new LinearLayout.LayoutParams(dp(33),dp(33)));
        stretch(header,text("Tag-it",26,INK,true),10);
        setup=button(peer==null?"配对":"连接设置",false,v->settings());header.addView(setup);
        add(page,header,0);
        add(page,text(peer==null?"未配对  ·  仍可保存草稿":"发送至  "+peer.origin,12,GREY,false),8);
        LinearLayout actions=row();
        choose=button("＋ 选一张图",true,v->pick());
        browse=button("手机草稿与记录",false,v->archive());
        stretch(actions,choose,0);stretch(actions,browse,10);
        add(page,actions,20);
        status=text("",14,GREY,false);
        if(draft==null) {
            LinearLayout empty=panel();
            TextView label=text("✳",42,BLUE,false);label.setGravity(Gravity.CENTER);add(empty,label,32);
            TextView title=text("收藏让你停下来的画面",19,INK,true);title.setGravity(Gravity.CENTER);add(empty,title,12);
            TextView detail=text("从相册选图，或在其他应用中\n选择「分享 → Tag-it」。",14,GREY,false);
            detail.setGravity(Gravity.CENTER);detail.setPadding(0,0,0,dp(42));add(empty,detail,10);
            empty.setOnClickListener(v->pick());add(page,empty,18);
            status.setText("图片先保存在手机上，只有点上传才会发送。");
            add(page,status,14);
        } else {
            Draft item=draft;
            getPreferences(0).edit().putString("latest",item.folder.getName()).apply();
            LinearLayout card=panel();
            ImageView preview=new ImageView(this);preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setContentDescription("当前图片预览");preview.setBackground(tile(Color.WHITE,0,10));
            preview.setClipToOutline(true);
            card.addView(preview,new LinearLayout.LayoutParams(-1,dp(245)));
            int ticket=previewTicket;
            worker.execute(()->{
                try {
                    Bitmap picture=Draft.read(item.image,1400);
                    ui.post(()->{if(ticket==previewTicket&&!isDestroyed())preview.setImageBitmap(picture);else picture.recycle();});
                }catch(Exception e){ui.post(()->{if(ticket==previewTicket)toast("无法显示图片预览");});}
            });
            String detail=item.meta.optString("type").toUpperCase(Locale.ROOT)
                    + String.format(Locale.ROOT,"  ·  %.2f MiB",item.image.length()/(double)Draft.MIB)
                    + (item.meta.optBoolean("converted")?"  ·  已转码":"");
            add(card,text(detail,12,GREY,false),8);
            add(card,text("喜欢哪里？",17,INK,true),14);
            if(item.complete()){
                TextView saved=text(item.note().isEmpty()?"没有添加笔记":item.note(),15,GREY,false);
                saved.setTextIsSelectable(true);add(card,saved,5);
            }else {
                note=field("例如，发梢的暖色晕染和柔和的阴影…");
                note.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_MULTI_LINE|InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
                note.setFilters(new InputFilter[]{new InputFilter.LengthFilter(2000)});
                note.setGravity(Gravity.TOP);note.setMinLines(2);note.setMaxLines(6);note.setText(item.note());
                caption=text("草稿已保存在手机",12,GREY,false);
                note.addTextChangedListener(new TextWatcher(){
                    public void beforeTextChanged(CharSequence s,int a,int b,int c){}
                    public void onTextChanged(CharSequence s,int a,int b,int c){}
                    public void afterTextChanged(Editable e){
                        caption.setText("保存中…");ui.removeCallbacks(persist);ui.postDelayed(persist,250);
                    }
                });
                add(card,note,8);add(card,caption,6);
            }
            add(page,card,16);
            if(!item.complete()){
                upload=button(actionTitle(),true,v->submit());
                add(page,upload,14);
            }
            add(page,status,12);
            if(item.complete()) {
                status.setText("✓  已保存到电脑    ·    "+item.meta.optString("origin"));
                status.setTextColor(BLUE);
                tags(item.result());
            }else if(item.meta.has("origin") && peer!=null && !peer.origin.equals(item.meta.optString("origin"))){
                status.setText("这份记录来自另一台电脑。点上传会把图片和笔记发到当前地址。");
            }else if("error".equals(item.status())){
                status.setText("电脑未能完成打标，可手动重试。");
            }else if(item.result()!=null) {
                status.setText("电脑已收到。点上方按钮查看进度，修改笔记将另存一条。");
            }else if(item.unconfirmed()){
                status.setText("手机草稿已保留。点「核对上传状态」只查询记录，不会重传。修改笔记将另存一条。");
            }else status.setText("不会自动重传。网络恢复后请手动上传。");
            Button erase=button("移除手机上的副本",false,v->remove(item));
            erase.setTextColor(GREY);
            erase.setOnClickListener(v->{if(!busy)remove(item);});
            add(page,erase,18);
        }
        scroll.post(()->scroll.scrollTo(0,0));
    }
    private String actionTitle(){
        if(peer==null)return "设置连接";
        switch(draft.action(peer)) {
            case CHECK:return "核对上传状态";
            case POLL:return "查询打标结果";
            case RETRY:return "重试打标";
            default:return "上传并打标";
        }
    }
    private boolean saveNote(){
        ui.removeCallbacks(persist);
        if(note==null||draft==null)return true;
        String value=note.getText().toString();
        if(value.equals(draft.note())){caption.setText("草稿已保存在手机");return true;}
        try {
            JSONObject changes=new JSONObject(draft.meta.toString());
            changes.put("note",value).put("id",UUID.randomUUID().toString());
            changes.remove("receipt");changes.remove("origin");
            draft.update(changes);
            caption.setText("已保存到手机  ·  "+value.length()+" / 2000");
            if(upload!=null)upload.setText(actionTitle());
            status.setText("不会自动重传。网络恢复后请手动上传。");
            status.setTextColor(GREY);
            return true;
        } catch(Exception e){caption.setText("保存失败，请检查手机可用空间");return false;}
    }
    private void tags(JSONObject receipt){
        JSONObject values=receipt.optJSONObject("tags");
        if(values==null)return;
        LinearLayout result=panel();
        add(result,text("作品标签",20,INK,true),0);
        JSONArray content=values.optJSONArray("内容");
        if(content!=null&&content.length()>0) add(result,text(listText(content),15,BLUE,true),8);
        for(int i=0;i<dimensions.length;i+=2){
            LinearLayout row=row();
            for(int j=i;j<i+2;j++) {
                String k=dimensions[j];LinearLayout cell=column();cell.setBackground(tile(LIGHT,0,10));
                cell.setPadding(dp(12),dp(10),dp(12),dp(12));
                add(cell,text(k,12,GREY,false),0);add(cell,text(values.optString(k,"未知"),15,INK,true),2);
                stretch(row,cell,j==i?0:8);
            }
            add(result,row,8);
        }
        String why=values.optString("依据");
        if(!why.isEmpty()){add(result,text("模型观察",14,INK,true),16);add(result,text(why,14,GREY,false),4);}
        JSONArray pending=receipt.optJSONArray("flags");
        if(pending!=null&&pending.length()>0) add(result,text("待核对 · "+listText(pending),13,ALERT,false),10);
        add(page,result,12);
    }
    private static String listText(JSONArray array) {
        List<String> words=new ArrayList<>();
        for(int n=0;n<array.length();n++)words.add(array.optString(n));
        return TextUtils.join("  ·  ",words);
    }
    private void remove(Draft item) {
        new AlertDialog.Builder(this).setTitle("移除本地图片和笔记？")
                .setMessage(item.complete()?"电脑上的记录会保留。":"若尚未上传，这份草稿将无法恢复。")
                .setNegativeButton("取消",null).setPositiveButton("移除",(dialog,w)->{
                    if(busy||draft!=item)return;
                    ui.removeCallbacks(persist);item.forget();
                    List<Draft> all=Draft.list(this);draft=all.isEmpty()?null:all.get(0);show();
                }).show();
    }
    private void archive(){
        if(!saveNote())return;
        List<Draft> all=Draft.list(this);
        if(all.isEmpty()){toast("选一张喜欢的图片开始收藏");return;}
        String[] titles=new String[all.size()];
        SimpleDateFormat date=new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA);
        for(int i=0;i<all.size();i++) {
            Draft d=all.get(i);
            String marker=d.complete()?"已打标":d.unconfirmed()?"待确认":d.result()==null?"待上传":
                    d.status().equals("error")?"可重试":"待查询";
            String fragment=d.note().replace('\n',' ').trim();
            if(fragment.length()>22) fragment=fragment.substring(0,22)+"…";
            titles[i]=marker+"  ·  "+date.format(new Date(d.meta.optLong("date")))+"   #"+d.folder.getName().substring(0,4)
                    +(fragment.isEmpty()?"":"\n"+fragment);
        }
        new AlertDialog.Builder(this).setTitle("手机草稿与记录 · "+all.size())
                .setItems(titles,(dialog,index)->{if(!busy){draft=all.get(index);show();}})
                .setNegativeButton("返回",null).show();
    }
    private void settings(){
        if(!saveNote())return;
        LinearLayout box=column();box.setPadding(dp(20),dp(8),dp(20),0);
        add(box,text("粘贴电脑生成的配对链接，或分别填写 HTTPS 地址和设备连接密钥。",14,GREY,false),5);
        EditText address=field("https://tag.example.com"),secret=field("设备连接密钥");
        address.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        address.setSingleLine();address.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        if(peer!=null)address.setText(peer.origin);
        address.setSelectAllOnFocus(true);
        if(peer!=null)secret.setHint("同一地址可留空，沿用已存密钥");
        secret.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        secret.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);secret.setSingleLine();
        add(box,address,14);add(box,secret,8);
        TextView hint=text("保存连接不会上传图片。",13,GREY,false);add(box,hint,8);
        AlertDialog dlg=new AlertDialog.Builder(this).setTitle("连接电脑").setView(box)
                .setNegativeButton("取消",null).setPositiveButton("保存",null).create();
        dlg.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dlg.show();
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            try {
                Pairing candidate=Pairing.parse(address.getText().toString(),secret.getText().toString(),peer);
                Vault.save(this,candidate);peer=candidate;dlg.dismiss();show();toast("已保存连接，请手动上传");
            }catch(IllegalArgumentException e){hint.setTextColor(ALERT);hint.setText(e.getMessage());}
            catch(Exception e){hint.setTextColor(ALERT);hint.setText("无法安全保存密钥，请检查系统安全设置和存储空间。");}
        });
    }
    private void working(boolean active,String message){
        busy=active;
        for(View b:new View[]{setup,choose,browse,upload,note})if(b!=null){b.setEnabled(!active);b.setAlpha(active?.58f:1f);}
        status.setText(message);status.setTextColor(active?BLUE:ALERT);
        if(upload!=null)upload.setText(active?"处理中…":actionTitle());
    }
    private void fail(String message) {
        ui.post(()->{if(!isDestroyed()){working(false,message);nextImport();}});
    }
    private Sync<JSONObject> transfer(Pairing config,Draft item){
        return new Sync<JSONObject>(){
            @Override void beforePost() throws IOException {
                boolean switched=item.meta.has("origin")&&!config.origin.equals(item.meta.optString("origin"));
                // Save the ID and destination before any bytes leave the phone.
                item.setUpload(config.origin,null,switched);
            }
            @Override JSONObject post() throws IOException {
                return TagApi.request(config,item.meta.optString("id"),item.image,item.meta.optString("type"),item.note());
            }
            @Override JSONObject fetch() throws IOException {
                return TagApi.request(config,item.meta.optString("id"),null,null,null);
            }
            @Override JSONObject recent() throws IOException {
                return TagApi.recent(config,item.meta.optString("id"));
            }
            @Override String status(JSONObject receipt){return receipt.optString("status");}
            @Override void save(JSONObject receipt) throws IOException {
                item.setUpload(config.origin,receipt,false);
            }
            @Override void progress(String message) {
                ui.post(()->{if(!isDestroyed()&&draft==item&&busy)status.setText(message);});
            }
        };
    }
    private void resetUpload(Draft item,boolean conflict,String message){
        if(Thread.currentThread().isInterrupted())return;
        try {
            item.setUpload(null,null,conflict);
            fail(message);
        }catch(Draft.StorageError e){fail("无法更新手机草稿，请检查手机存储空间。");}
    }
    private void interruptedQuery(Draft item){
        if(item.result()==null)fail("暂时无法确认电脑是否收图。手机草稿已保留，请稍后点「核对上传状态」。");
        else if("error".equals(item.status()))fail("无法核对上次的打标错误，尚未重发。请稍后再试。");
        else fail("电脑已收到图片，进度查询暂时中断。请稍后点「查询打标结果」，无需重传。");
    }
    private void submit(){
        if(busy)return;
        if(peer==null){settings();return;}
        final Pairing config=peer;final Draft item=draft;
        final Sync.Action action=item.action(config);
        if(!saveNote())return;
        // A note edit can change a query button into an upload during the debounce interval.
        if(item.action(config)!=action){toast("新笔记已保存。如需上传，请点「上传并打标」");return;}
        working(true,action==Sync.Action.UPLOAD?"正在上传到电脑…":"正在查询电脑…");
        worker.execute(()->{
            try {
                transfer(config,item).run(action);
                ui.post(()->{
                    if(isDestroyed()||draft!=item)return;
                    busy=false;show();
                    if(draft.complete())scroll.post(()->scroll.smoothScrollTo(0,Math.max(0,status.getTop()-dp(12))));
                    nextImport();
                });
            } catch(Sync.Missing e) {
                resetUpload(item,false,"电脑暂未查到这条记录。手机草稿已保留，可手动上传。");
            } catch(Draft.StorageError e) {
                fail("手机无法保存上传状态，请检查可用空间。请保留本机草稿。");
            } catch(TagApi.ResponseError e) {
                if(e.uploading&&e.code==409)resetUpload(item,true,e.getMessage()+" 再次上传将使用新编号。");
                else if(e.uploading&&e.code>=400&&e.code<500)resetUpload(item,false,e.getMessage()+" 手机草稿已保留。");
                else if(e.code==401||e.code==403)fail(e.getMessage()+" 手机草稿已保留。");
                else interruptedQuery(item);
            } catch(InterruptedException e) {Thread.currentThread().interrupt();}
            catch(IOException e){interruptedQuery(item);}
            catch(RuntimeException e){fail("无法读取当前记录，请保留手机草稿并检查连接设置。");}
        });
    }
}
