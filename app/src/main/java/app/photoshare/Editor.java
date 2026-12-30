package app.photoshare;

import android.app.*;
import android.content.*;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;


public final class Editor extends Activity {
    static final int PAPER=0xff171a20,BG=0xff0c0e11,TEXT=0xfff1f3f6,SOFT=0xffa3aab6,
            ACCENT=0xff95efd0,FADED=0xff203933,LINE=0xff30343b;
    static final int LOGO=11;
    static final int PRESETS=0,COLOR=1,CROP=2,MARK=3,CURVE=4;
    private static final int BASIC=0,FILTERS=1;
    private int colorGroup=BASIC;
    private boolean filtering(){return tab==COLOR&&colorGroup==FILTERS;}
    private static final int[] PARAMETERS={Recipe.EXPOSURE,Recipe.CONTRAST,Recipe.HIGHLIGHTS,
            Recipe.SHADOWS,Recipe.TEMPERATURE,Recipe.SATURATION,Recipe.TINT,Recipe.MIDTONES,
            Recipe.WHITES,Recipe.BLACKS,Recipe.VIBRANCE,Recipe.HUE};
    int curveChannel;
    private CurvePanel curvePanel;
    private FrameLayout stage;
    private LinearLayout header;
    private FrameLayout overlay;
    private View rollToggle;
    private ImageView cover;
    private boolean panelOpen;
    private View undoButton,redoButton,resetButton,caret;
    private boolean reelOpen=true;
    private Curves savedCurves;
    private int returnTab;
    private static final String[] TOOLS={"预设","调色","构图","水印"};
    static class Shot {
        final Uri uri;
        final String identity, name;
        Recipe initial=new Recipe();
        boolean dirty(){return !settings.same(initial);}
        Recipe settings=new Recipe();
        Bitmap thumb;
        volatile boolean wanted;
        boolean loading;
        // Keep only edit parameters, never image copies, in the per-photo timeline.
        Recipe committed=new Recipe();
        final ArrayDeque<Recipe> past=new ArrayDeque<>(),future=new ArrayDeque<>();
        Shot(Uri uri, Photo photo){
            this.uri=uri;
            identity=photo.ratingKey();
            name=photo.name();
        }
        void commit(){
            if(settings.same(committed))return;
            if(past.size()>=60)past.removeFirst();
            past.addLast(committed);
            committed=new Recipe(settings);
            future.clear();
        }
        boolean usesLogo(String key){
            if(settings.logo.equals(key))return true;
            for(Recipe entry:past)if(entry.logo.equals(key))return true;
            for(Recipe entry:future)if(entry.logo.equals(key))return true;
            return false;
        }
    }
    private final List<Shot> shots=new ArrayList<>();
    final Map<String,Bitmap> logos=new HashMap<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService small=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private Imaging imaging;
    private int index,adjust,wmControl;
    private boolean adjusting(){return tab==COLOR&&colorGroup==BASIC;}
    private int parameter(){return adjust;}
    int tab=COLOR;
    private boolean busy, detailLoading, leaving;
    private volatile long request;
    private volatile int selection;
    private float d;
    private LinearLayout root,controls,nav;
    private FrameLayout strip;
    private TextView counter,sliderValue,sliderLabel;
    private HorizontalScrollView reel;
    private Preview preview;
    private SeekBar slider;
    private final Map<Integer, ImageView> tiles=new HashMap<>();
    private final Set<Shot> loaded=new HashSet<>();
    private int firstTile=-1,lastTile=-1;
    private final ArrayList<Bitmap> looks=new ArrayList<>();
    private Bitmap base,pendingDetail;
    Bitmap source,graded;
    String message="正在读取照片…";
    private int sourceSide;
    private AlertDialog progress;
    private final Runnable polish=()->render(false);

    static Intent edit(Context owner,AlbumStore.Album album,Photo original){
        return new Intent(owner,Editor.class).putExtra("album",album.id())
                .putExtra("folder",EditStore.folder(album)).putExtra("photo",original.previewSource().ratingKey());
    }
    private AlbumStore.Album album;
    private final List<Shot> excluded=new ArrayList<>();
    private TextView done;
    private final ExecutorService saves=Executors.newSingleThreadExecutor();

    private void openAlbum(Bundle saved){
        album=new AlbumStore(this).find(getIntent().getStringExtra("album"));
        if(album==null||!EditStore.folder(album).equals(getIntent().getStringExtra("folder"))){
            toast("相册已变更");finish();return;
        }
        worker.execute(()->{
            try {
                if(EditStore.get(this).pending(album.id()))throw new java.io.IOException("请等本批成片生成完成");
                Map<String,EditStore.Edit> edits=EditStore.get(this).read(album);
                List<Photo> originals=AlbumMedia.scan(getContentResolver(),album.folder());
                String focus=saved==null?getIntent().getStringExtra("photo"):saved.getString("focus");
                Set<String> removed=new HashSet<>();
                Map<String,Bundle> restored=new HashMap<>();
                if(saved!=null){
                    ArrayList<String> omitted=saved.getStringArrayList("excluded");
                    if(omitted!=null)removed.addAll(omitted);
                    for(int i=0;i<saved.getInt("count");i++){
                        Bundle entry=saved.getBundle("shot"+i);
                        restored.put(entry.getString("source"),entry);
                    }
                }
                List<Shot> available=new ArrayList<>(),omitted=new ArrayList<>();
                int selected=-1,invalid=0;
                for(Photo photo:originals){
                    if(Thread.currentThread().isInterrupted())return;
                    // A RAW+JPG capture is represented by its editable JPG, even when opened through the RAW filter.
                    if(photo.format()==PhotoNames.Format.RAW)continue;
                    Shot shot=new Shot(AlbumMedia.photoDocument(album.folder(),photo),photo);
                    Bundle entry=restored.remove(shot.identity);
                    if(entry!=null){
                        shot.settings=new Recipe(entry);
                        shot.initial=new Recipe(entry.getBundle("before"));
                    }else{
                        EditStore.Edit stored=edits.get(shot.identity);
                        if(stored!=null){
                            try { shot.settings=Recipe.parse(stored.recipe()); }
                            catch(org.json.JSONException|RuntimeException bad){invalid++;continue;}
                        }
                        shot.initial=new Recipe(shot.settings);
                    }
                    shot.committed=new Recipe(shot.settings);
                    if(removed.contains(shot.identity)){omitted.add(shot);continue;}
                    if(shot.identity.equals(focus))selected=available.size();
                    available.add(shot);
                }
                int position=selected,skipped=invalid;
                ui.post(()->{
                    if(leaving)return;
                    if(position<0 || !restored.isEmpty()){
                        toast("原片已变更或无法读取历史参数，请重新进入修图");finish();return;
                    }
                    if(skipped>0)toast(skipped+" 张照片的历史参数无法读取，已跳过");
                    shots.addAll(available);
                    excluded.addAll(omitted);
                    index=position;
                    workspace();
                    select(position);
                });
            }catch(Exception ex){
                ui.post(()->{if(!leaving){toast("无法打开编辑器，请检查相册或正在生成的任务");finish();}});
            }
        });
    }
    private void restoreLogo(Recipe p){
        if(!p.mark||p.logo.isEmpty()||logos.containsKey(p.logo))return;
        String key=p.logo;
        logos.put(key,null);
        small.execute(()->{
            try {
                Bitmap logo=imaging.decode(Uri.parse(key),2048,4000000,false);
                ui.post(()->{if(!leaving){logos.put(key,logo);preview.invalidate();}});
            }catch(Exception|OutOfMemoryError ex){ui.post(()->{if(!leaving)toast("请重新选择图片水印");});}
        });
    }
    private void pickMore(){
        String[] names=new String[excluded.size()];
        for(int j=0;j<names.length;j++)names[j]=excluded.get(j).name;
        boolean[] checked=new boolean[names.length];
        new AlertDialog.Builder(this).setTitle("重新加入已移除的照片")
                .setMultiChoiceItems(names,checked,(dialog,k,on)->checked[k]=on)
                .setNegativeButton("取消",null)
                .setPositiveButton("加入本批",(dialog,k)->{
                    int first=shots.size();
                    for(int i=0;i<checked.length;i++)if(checked[i])shots.add(excluded.get(i));
                    if(first<shots.size()){
                        excluded.removeAll(shots.subList(first,shots.size()));
                        select(first);
                    }
                }).show();
    }
    private int dirtyCount(){
        int count=0;
        for(Shot shot:shots)if(shot.dirty())count++;
        return count;
    }
    private void updateDone(){
        int n=dirtyCount();
        if(done==null)return;
        done.setText(n>1?"完成·"+n:"完成");
        done.setContentDescription("完成并保存本次修改的 "+n+" 张照片");
    }
    private void discard(){
        if(busy)return;
        if(dirtyCount()==0){finish();return;}
        new AlertDialog.Builder(this).setTitle("放弃本次修改？")
                .setMessage("本次修改的 "+dirtyCount()+" 张照片将恢复到进入时的状态。")
                .setPositiveButton("放弃修改",(dialog,k)->finish())
                .setNegativeButton("继续编辑",null).show();
    }
    private void confirmEdits(){
        if(busy)return;
        if(shots.isEmpty()){toast("请等照片加载完成");return;}
        Map<String,String> changes=new LinkedHashMap<>();
        try {
            for(Shot shot:shots)if(shot.dirty()){
                if(shot.settings.mark&&!shot.settings.logo.isEmpty()&&logos.get(shot.settings.logo)==null){
                    toast("请先检查水印图片是否已加载");return;
                }
                changes.put(shot.identity,shot.settings.json());
            }
        }catch(org.json.JSONException error){toast("调整参数无法保存");return;}
        if(changes.isEmpty()){finish();return;}
        busy=true;
        progress=new AlertDialog.Builder(this).setMessage("正在保存调整…").setCancelable(false).show();
        saves.execute(()->{
            try {
                AlbumStore.Album latest=new AlbumStore(this).find(album.id());
                if(latest==null||!EditStore.folder(album).equals(EditStore.folder(latest)))
                    throw new IllegalStateException("相册文件夹已变更");
                EditStore.get(this).enqueue(album,changes);
                ui.post(()->{
                    if(leaving)return;
                    try{
                        EditService.start(this);
                        toast("已保存 "+changes.size()+" 张调整，正在后台生成成片");
                        setResult(RESULT_OK);
                    }catch(RuntimeException unavailable){
                        toast("调整已保存，生成任务暂停，请在选片页继续");
                    }
                    AlbumSignals.editing(album.id());
                    finish();
                });
            } catch(RuntimeException error) {
                ui.post(()->{
                    if(leaving)return;
                    progress.dismiss();
                    busy=false;
                    toast("未保存，请检查空间或等待上一批处理完成");
                });
            }
        });
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        d=getResources().getDisplayMetrics().density;
        imaging=new Imaging(getContentResolver());
        getWindow().setStatusBarColor(Color.BLACK);
        getWindow().setBackgroundDrawable(new ColorDrawable(BG));
        getWindow().setNavigationBarColor(Color.BLACK);
        getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        root=col();
        root.setBackgroundColor(Color.BLACK);
        if(Build.VERSION.SDK_INT>=30) getWindow().setDecorFitsSystemWindows(false);
        else root.setFitsSystemWindows(true);
        root.setOnApplyWindowInsetsListener((v,i)->{
            if(Build.VERSION.SDK_INT<30)return i;
            Insets a=i.getInsets(WindowInsets.Type.systemBars()|WindowInsets.Type.displayCutout());
            v.setPadding(a.left,a.top,a.right,a.bottom);
            return i;
        });
        setContentView(root);
        root.addView(label("正在打开相册…",15,SOFT,false),lp(-1,-1));
        if(saved!=null && saved.containsKey("focus")){
            tab=saved.getInt("tab");
            returnTab=COLOR;
            if(saved.containsKey("colorGroup"))colorGroup=saved.getInt("colorGroup");
            else if(tab==0){tab=COLOR;colorGroup=FILTERS;}
            if(tab==CURVE && saved.containsKey("initialCurves"))
                savedCurves=new Curves(saved.getBundle("initialCurves"));
            curveChannel=saved.getInt("curveChannel");
            if(saved.containsKey("adjustment")) {
                adjust=saved.getInt("adjustment");
                reelOpen=saved.getBoolean("reelOpen");
                panelOpen=saved.getBoolean("panelOpen",true);
                wmControl=saved.getInt("wmControl");
            } else {
                if(tab>=2)tab--;
                adjust=saved.getInt("lightControl");
            }
        }
        openAlbum(saved);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(shots.isEmpty())return;
        out.putString("focus",shots.get(index).identity);
        ArrayList<String> omitted=new ArrayList<>();
        for(Shot shot:excluded)omitted.add(shot.identity);
        out.putStringArrayList("excluded",omitted);
        out.putInt("tab",tab);
        out.putInt("colorGroup",colorGroup);
        if(savedCurves!=null) {
            Bundle first=new Bundle();
            savedCurves.save(first);
            out.putBundle("initialCurves",first);
        }
        out.putInt("curveChannel",curveChannel);
        out.putInt("adjustment",adjust);
        out.putBoolean("reelOpen",reelOpen);
        out.putBoolean("panelOpen",panelOpen);
        out.putInt("wmControl",wmControl);
        // Re-scan the unchanged photos instead of putting the whole album in the activity bundle.
        int count=0;
        for(Shot shot:shots){
            if(shot!=shots.get(index) && !shot.dirty())continue;
            Bundle entry=shot.settings.save();
            entry.putString("source",shot.identity);
            entry.putBundle("before",shot.initial.save());
            out.putBundle("shot"+count++,entry);
        }
        out.putInt("count",count);
    }
    @Override protected void onDestroy() {
        leaving=true;
        request++;
        selection++;
        ui.removeCallbacksAndMessages(null);
        small.shutdownNow();
        worker.shutdownNow();
        saves.shutdown();
        if(progress!=null)progress.dismiss();
        super.onDestroy();
    }
    @Override public void onBackPressed(){discard();}
    Recipe current(){return shots.isEmpty()?null:shots.get(index).settings;}
    private int dp(float x){return Math.round(d*x);}
    private LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private LinearLayout.LayoutParams lp(int w,int h){return new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h));}
    private LinearLayout.LayoutParams weight(int h){return new LinearLayout.LayoutParams(0,h<0?h:dp(h),1);}
    private void gap(LinearLayout v,int x){v.addView(new View(this),lp(x,1));}
    private void space(LinearLayout v,int h){v.addView(new View(this),lp(1,h));}
    private void fill(LinearLayout l){l.addView(new View(this),new LinearLayout.LayoutParams(-1,0,1));}
    private GradientDrawable shape(int color,float radius,int line) {
        GradientDrawable s=new GradientDrawable();
        s.setCornerRadius(dp(radius)); s.setColor(color);
        if(line!=0)s.setStroke(dp(1.5f),line);
        return s;
    }
    private TextView label(String t,int size,int color,boolean bold) {
        TextView v=new TextView(this);
        v.setText(t); v.setTextColor(color); v.setTextSize(size); v.setGravity(Gravity.CENTER);
        if(bold)v.setTypeface(Typeface.create("sans-serif-medium",Typeface.NORMAL));
        v.setSingleLine(true);v.setIncludeFontPadding(false);
        return v;
    }
    private void action(View v,String desc,Runnable run) {
        v.setContentDescription(desc);
        v.setFocusableInTouchMode(false);
        v.setOnClickListener(it->run.run());
        v.setOnTouchListener((it,e)->{
            int a=e.getActionMasked();
            if(a==MotionEvent.ACTION_DOWN)it.setAlpha(.62f);
            if(a==MotionEvent.ACTION_UP||a==MotionEvent.ACTION_CANCEL)it.setAlpha(1);
            return false;
        });
    }
    private View icon(int id,String desc,int color,Runnable run){
        Glyph g=new Glyph(this,id,color);
        if(id==18)g.setPadding(dp(9),dp(9),dp(9),dp(9));
        else if(id==8 || id==5 || id==13 || id==14)g.setPadding(dp(7),dp(7),dp(7),dp(7));
        g.setBackgroundColor(Color.TRANSPARENT);
        action(g,desc,run);
        return g;
    }
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
    private void pick(int kind) {
        if(busy)return;
        Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try{ startActivityForResult(intent,kind); }
        catch(ActivityNotFoundException failure){toast("未找到可用的相册");}
    }
    @Override protected void onActivityResult(int kind,int result,Intent data) {
        super.onActivityResult(kind,result,data);
        if(result!=RESULT_OK || data==null) return;
        LinkedHashSet<Uri> uris=new LinkedHashSet<>();
        if(data.getClipData()!=null) {
            ClipData items=data.getClipData();
            for(int i=0;i<items.getItemCount();i++)uris.add(items.getItemAt(i).getUri());
        }
        if(data.getData()!=null)uris.add(data.getData());
        uris.remove(null);
        if(uris.isEmpty())return;
        if(kind==LOGO && current()!=null) {
            Uri uri=uris.iterator().next();
            try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}
            catch(SecurityException denied){toast("请选择能长期读取的本地水印");return;}
            Recipe p=current();
            small.execute(()->{
                try {
                    Bitmap bm=imaging.decode(uri,2048,4000000,false);
                    ui.post(()->{
                        if(leaving || current()!=p)return;
                        logos.put(uri.toString(),bm);
                        p.logo=uri.toString();p.mark=true;
                        panel();changed();
                    });
                }catch(Exception|OutOfMemoryError ex){ui.post(()->toast("水印图片读取失败"));}
            });
            return;
        }
    }
    private void loadThumb(Shot shot) {
        shot.wanted=true;
        if(shot.thumb!=null || shot.loading)return;
        shot.loading=true;
        small.execute(()->{
            Bitmap image=null;
            try {
                if(shot.wanted)image=imaging.decode(shot.uri,200,40000,false);
            }catch(Exception|OutOfMemoryError ignored){}
            Bitmap result=image;
            ui.post(()->{
                shot.loading=false;
                if(leaving || !shot.wanted)return;
                if(result==null)return;
                shot.thumb=result;
                int pos=shots.indexOf(shot);
                ImageView tile=tiles.get(pos);
                if(tile!=null)tile.setImageBitmap(result);
                if(pos==index){cover.setImageBitmap(result);filterTiles(shot);}
            });
        });
    }
    private void workspace(){
        root.removeAllViews();
        header=row();
        header.setPadding(dp(5),0,dp(13),0);
        header.setBackgroundColor(Color.BLACK);
        header.addView(icon(18,"退出编辑",TEXT,this::onBackPressed),lp(40,46));
        counter=label("",13,SOFT,false);
        header.addView(counter,weight(40));
        undoButton=icon(13,"撤销",TEXT,()->restoreStep(false));
        redoButton=icon(14,"重做",TEXT,()->restoreStep(true));
        resetButton=icon(5,"重置当前照片",TEXT,this::reset);
        header.addView(undoButton,lp(43,44));
        header.addView(redoButton,lp(43,44));
        header.addView(resetButton,lp(42,44));
        gap(header,9);
        done=label("完成",14,Color.BLACK,true);
        done.setBackground(shape(ACCENT,7,0));
        action(done,"完成并保存本次修图",this::confirmEdits);
        done.setMinWidth(dp(58));
        done.setPadding(dp(10),0,dp(10),0);
        header.addView(done,lp(-2,34));
        updateDone();
        root.addView(header,lp(-1,51));
        preview=new Preview(this);
        stage=new FrameLayout(this);
        stage.addView(preview,new FrameLayout.LayoutParams(-1,-1));
        root.addView(stage,new LinearLayout.LayoutParams(-1,0,1));

        overlay=new FrameLayout(this);
        stage.addView(overlay,new FrameLayout.LayoutParams(-1,-1));
        FrameLayout stack=new FrameLayout(this);
        action(stack,"展开照片列表",this::toggleReel);
        rollToggle=stack;
        View rear=new View(this);
        rear.setBackground(shape(0xff3e424a,8,0));
        rear.setRotation(10);
        FrameLayout.LayoutParams rearLp=new FrameLayout.LayoutParams(dp(46),dp(48),Gravity.CENTER);
        rearLp.setMargins(dp(5),0,0,dp(4));
        stack.addView(rear,rearLp);
        cover=new ImageView(this);
        cover.setBackground(shape(LINE,7,0));
        cover.setClipToOutline(true);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        cover.setForeground(shape(0,7,0x62ffffff));
        FrameLayout.LayoutParams coverLp=new FrameLayout.LayoutParams(dp(47),dp(49),Gravity.START|Gravity.CENTER_VERTICAL);
        coverLp.setMargins(dp(2),dp(4),0,0);
        stack.addView(cover,coverLp);
        caret=new Glyph(this,19,TEXT);
        caret.setBackground(shape(0xc914171b,14,0x49ffffff));
        caret.setPadding(dp(3),dp(3),dp(3),dp(3));
        FrameLayout.LayoutParams arrowLp=new FrameLayout.LayoutParams(dp(26),dp(26),Gravity.END|Gravity.CENTER_VERTICAL);
        stack.addView(caret,arrowLp);
        FrameLayout.LayoutParams stackLp=new FrameLayout.LayoutParams(dp(64),dp(62),Gravity.START|Gravity.BOTTOM);
        stackLp.setMargins(dp(6),0,0,dp(7));
        overlay.addView(stack,stackLp);

        reel=scroll();
        strip=new FrameLayout(this);
        reel.setOnScrollChangeListener((v,x,y,oldX,oldY)->bindVisibleTiles());
        reel.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(r-l!=or-ol)centerReel();
        });
        reel.setBackground(shape(0xd0101318,13,0x24ffffff));
        reel.addView(strip,new FrameLayout.LayoutParams(-2,dp(59)));
        FrameLayout.LayoutParams reelLp=new FrameLayout.LayoutParams(-1,dp(59),Gravity.BOTTOM);
        reelLp.setMargins(dp(74),0,dp(65),dp(7));
        overlay.addView(reel,reelLp);

        LinearLayout tools=col();
        tools.setGravity(Gravity.CENTER);
        tools.setBackground(shape(0x96050709,19,0x27ffffff));
        LinearLayout sync=col();
        sync.setGravity(Gravity.CENTER);
        sync.addView(new Glyph(this,20,TEXT),lp(24,23));
        space(sync,2);
        sync.addView(label("套用",10,TEXT,true),lp(-1,14));
        action(sync,"批量套用",this::applyBatch);
        tools.addView(sync,lp(45,49));
        View compare=new Glyph(this,21,TEXT);
        compare.setPadding(dp(10),dp(8),dp(10),dp(9));
        compare.setContentDescription("按住对比原图");
        compare.setOnTouchListener((v,e)->{
            int event=e.getActionMasked();
            if(event==MotionEvent.ACTION_DOWN) {
                preview.compareOriginal(true);
                v.setAlpha(.58f);
            } else if(event==MotionEvent.ACTION_UP || event==MotionEvent.ACTION_CANCEL) {
                preview.compareOriginal(false);
                v.setAlpha(1);
            }
            return true;
        });
        tools.addView(compare,lp(45,42));
        FrameLayout.LayoutParams side=new FrameLayout.LayoutParams(dp(45),dp(94),Gravity.END|Gravity.BOTTOM);
        side.setMargins(0,0,dp(10),dp(9));
        overlay.addView(tools,side);
        controls=col();
        controls.setBackgroundColor(PAPER);
        root.addView(controls,lp(-1,124));
        nav=row();
        nav.setBackgroundColor(Color.BLACK);
        root.addView(nav,lp(-1,55));
        root.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            if(b!=ob||r!=or) compact();
        });
        compact();
        switchTab(tab);
    }
    private void toggleReel(){
        reelOpen=!reelOpen;
        compact();
        centerReel();
    }
    void toggleOverlay(){
        if(tab==CURVE)return;
        overlay.setVisibility(overlay.getVisibility()==View.VISIBLE?View.GONE:View.VISIBLE);
    }
    boolean framing(){return tab==CROP && panelOpen;}
    boolean marking(){return tab==MARK && panelOpen;}
    private void foldPanel(){
        panelOpen=false;
        if(tab==CROP)preview.resetZoom();
        compact();
        navigation();
        preview.invalidate();
    }
    private void navigation(){
        nav.removeAllViews();
        Recipe p=current();
        if(p==null)return;
        for(int i=0;i<TOOLS.length;i++) {
            int k=i;
            boolean active=panelOpen&&tab==i;
            LinearLayout button=col();
            button.setGravity(Gravity.CENTER);
            TextView name=label(TOOLS[i],15,active?ACCENT:SOFT,active);
            button.addView(name,lp(-1,26));
            space(button,4);
            boolean edited=i==COLOR?p.colorChanged():i==CROP?p.turns!=0||p.angle!=0||
                    !p.crop.equals(new RectF(0,0,1,1)):i==MARK&&p.mark;
            View indicator=new View(this);
            if(active || edited)indicator.setBackground(shape(active?ACCENT:TEXT,3,0));
            button.addView(indicator,lp(active?19:4,4));
            action(button,TOOLS[i]+(active?"，点击收起":"，点击展开"),()->{
                if(panelOpen && tab==k)foldPanel();
                else {panelOpen=true;switchTab(k);}
            });
            nav.addView(button,weight(-1));
        }
    }
    private void compact(){
        if(reel==null)return;
        int height=root.getHeight()-root.getPaddingTop()-root.getPaddingBottom();
        boolean curve=tab==CURVE;
        int visible=curve?View.GONE:View.VISIBLE;
        header.setVisibility(visible);
        controls.setVisibility(curve||!panelOpen?View.GONE:View.VISIBLE);
        nav.setVisibility(visible);
        reel.setVisibility(reelOpen?View.VISIBLE:View.GONE);
        caret.setRotation(reelOpen?180:0);
        rollToggle.setContentDescription(reelOpen?"收起照片列表":"展开照片列表");
        FrameLayout.LayoutParams frame=(FrameLayout.LayoutParams)preview.getLayoutParams();
        int bottom=curve?dp(CurvePanel.BAR_HEIGHT):0;
        if(frame.bottomMargin!=bottom){
            frame.bottomMargin=bottom;
            preview.requestLayout();
        }
        boolean shortScreen=height<dp(540);
        int panelHeight=dp(tab==PRESETS?100:tab==COLOR?
                (filtering()?(shortScreen?132:159):124):104);
        if(controls.getLayoutParams().height!=panelHeight){
            controls.getLayoutParams().height=panelHeight;
            controls.requestLayout();
        }
    }
    private HorizontalScrollView scroll(){
        HorizontalScrollView v=new HorizontalScrollView(this);
        v.setHorizontalScrollBarEnabled(false);
        v.setOverScrollMode(View.OVER_SCROLL_NEVER);
        return v;
    }
    private int reelStart(){return dp(excluded.isEmpty()?6:57);}
    private void centerReel(){
        if(!reelOpen){bindVisibleTiles();return;}
        reel.post(()->{
            if(leaving||shots.isEmpty())return;
            int center=reelStart()+index*dp(52)+dp(23);
            reel.scrollTo(Math.max(0,center-reel.getWidth()/2),0);
            bindVisibleTiles();
        });
    }
    private void thumbnails(){
        strip.setMinimumWidth(reelStart()+shots.size()*dp(52)+dp(1));
        firstTile=lastTile=-1;
        tiles.clear();
        strip.removeAllViews();
        if(!excluded.isEmpty()){
            View plus=icon(6,"重新加入已移除的照片",TEXT,this::pickMore);
            plus.setPadding(dp(9),dp(9),dp(9),dp(9));
            plus.setBackground(shape(PAPER,9,LINE));
            FrameLayout.LayoutParams size=new FrameLayout.LayoutParams(dp(42),dp(42),Gravity.CENTER_VERTICAL);
            size.leftMargin=dp(6);
            strip.addView(plus,size);
        }
        bindVisibleTiles();
    }

    // The scroll range covers the entire album. Keep only the viewport and a small buffer decoded.
    private void bindVisibleTiles(){
        if(shots.isEmpty() || leaving)return;
        int first=reelOpen?Math.min(shots.size(),Math.max(0,reel.getScrollX()/dp(52)-3)):0;
        int end=reelOpen?Math.min(shots.size(),(reel.getScrollX()+reel.getWidth())/dp(52)+3):0;
        if(firstTile==first && lastTile==end)return;
        firstTile=first;
        lastTile=end;
        Shot selected=shots.get(index);
        Set<Shot> visible=new HashSet<>(shots.subList(first,end));
        visible.add(selected);
        loaded.removeIf(shot->{
            if(visible.contains(shot))return false;
            shot.wanted=false;
            shot.thumb=null;
            return true;
        });
        loaded.add(selected);
        loadThumb(selected);
        cover.setImageBitmap(selected.thumb);
        tiles.entrySet().removeIf(entry->{
            if(entry.getKey()>=first && entry.getKey()<end)return false;
            strip.removeView((View)entry.getValue().getParent());
            return true;
        });
        for(int pos=first;pos<end;pos++){
            if(tiles.containsKey(pos))continue;
            Shot shot=shots.get(pos);
            loaded.add(shot);
            loadThumb(shot);
            addTile(shot,pos);
        }
    }

    private void addTile(Shot shot,int pos){
        ImageView tile=new ImageView(this);
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setImageBitmap(shot.thumb);
        tile.setBackground(shape(LINE,7,0));
        tile.setClipToOutline(true);
        FrameLayout box=new FrameLayout(this);
        box.setBackground(shape(BG,10,index==pos?ACCENT:0));
        int a=dp(3);
        box.setPadding(a,a,a,a);
        box.addView(tile,new FrameLayout.LayoutParams(-1,-1));
        if(shot.dirty()){
            View dot=new View(this);
            dot.setBackground(shape(ACCENT,5,0));
            FrameLayout.LayoutParams dotLp=new FrameLayout.LayoutParams(dp(7),dp(7),Gravity.END|Gravity.BOTTOM);
            dotLp.setMargins(0,0,dp(3),dp(3));
            box.addView(dot,dotLp);
        }
        action(box,"第 "+(pos+1)+" 张，"+shot.name,()->{if(index!=pos || source==null)select(pos);});
        box.setOnLongClickListener(v->{remove(pos);return true;});
        FrameLayout.LayoutParams size=new FrameLayout.LayoutParams(dp(47),dp(47),Gravity.CENTER_VERTICAL);
        size.leftMargin=reelStart()+pos*dp(52);
        strip.addView(box,size);
        tiles.put(pos,tile);
    }
    private void remove(int pos){
        new AlertDialog.Builder(this).setTitle("移除照片并放弃它的本次修改？")
            .setNegativeButton("取消",null).setPositiveButton("移除",(a,b)->{
                Shot removed=shots.remove(pos);
                removed.settings=new Recipe(removed.initial);
                removed.committed=new Recipe(removed.initial);
                removed.past.clear();
                removed.future.clear();
                excluded.add(removed);
                if(shots.isEmpty()){
                    selection++;request++;
                    source=graded=base=null;
                    finish();
                } else select(Math.min(shots.size()-1,index-(pos<index?1:0)));
            }).show();
    }
    private void select(int pos) {
        index=pos;
        restoreLogo(current());
        int id=++selection;
        ++request;

        detailLoading=false;
        message="正在读取照片…";
        base=source=graded=pendingDetail=null;
        looks.clear();
        sourceSide=0;
        preview.resetZoom();
        overlay.setVisibility(tab==CURVE?View.GONE:View.VISIBLE);
        updateDone();
        counter.setText((pos+1)+" / "+shots.size());
        navigation();
        updateHistory();
        thumbnails();
        centerReel();
        if(shots.get(pos).thumb!=null) filterTiles(shots.get(pos));
        if(!filtering() || looks.isEmpty())panel();
        Shot shot=shots.get(pos);
        int target=Math.max(1500,Math.min(2400,Math.max(root.getWidth(),root.getHeight())));
        worker.execute(()->{
            if(selection!=id)return;
            try {
                Bitmap b=imaging.decode(shot.uri,target,4600000,false);
                if(selection!=id){b.recycle();return;}
                Bitmap quick=scaled(b,920);
                ui.post(()->{
                    if(id!=selection)return;
                    source=b;base=quick;sourceSide=target;
                    refreshHistogram();
                    render(false);
                    preview.invalidate();
                });
            }catch(Exception|OutOfMemoryError ex) {
                ui.post(()->{
                    if(id!=selection)return;

                    message="读取失败，点缩略图重试";
                    preview.invalidate();
                    toast("请尝试本地的 JPG、PNG 或 HEIC 照片");
                });
            }
        });
    }
    private Bitmap scaled(Bitmap b,int side) {
        float s=Math.min(1,side/(float)Math.max(b.getWidth(),b.getHeight()));
        return Bitmap.createScaledBitmap(b,Math.max(1,Math.round(s*b.getWidth())),
                Math.max(1,Math.round(s*b.getHeight())),true);
    }
    void detail(float z){
        int max=Runtime.getRuntime().maxMemory()>=384L<<20?4608:3264;
        if(z<1.6f||source==null||detailLoading||sourceSide>=max||busy||Math.max(source.getWidth(),source.getHeight())<sourceSide-1)return;
        if(pendingDetail!=null)return;
        detailLoading=true;
        Shot shot=shots.get(index);
        int id=selection;
        worker.execute(()->{
            if(id!=selection)return;
            try{
                Bitmap full=imaging.decode(shot.uri,max,max==4608?12800000:6800000,false);
                ui.post(()->{
                    if(id!=selection){full.recycle();return;}
                    detailLoading=false;
                    if(full.getWidth()<=source.getWidth() && full.getHeight()<=source.getHeight()) {
                        full.recycle();
                        sourceSide=max;
                        return;
                    }
                    // Keep the displayed pair intact while the larger original is being graded.
                    pendingDetail=full;
                    render(false);
                });
            }catch(Exception|OutOfMemoryError error) {
                ui.post(()->{if(id==selection){detailLoading=false;sourceSide=max;}});
            }
        });
    }
    private void showFrame(Bitmap input,Bitmap result){
        if(input==pendingDetail && input!=null) {
            source=input;
            sourceSide=Integer.MAX_VALUE;
            pendingDetail=null;
        }
        graded=result;
        preview.invalidate();
    }
    private void render(boolean fast){
        ui.removeCallbacks(polish);
        long seq=++request;
        Recipe p=current();
        if(source==null || p==null || busy)return;
        Bitmap full=pendingDetail!=null?pendingDetail:source;
        if(!p.colorChanged()) {
            showFrame(full,null);
            return;
        }
        Bitmap input=fast?base:full;
        Recipe copy=new Recipe(p);
        worker.execute(()->{
            if(seq!=request)return;
            Bitmap result=null;
            try{
                result=input.copy(Bitmap.Config.ARGB_8888,true);
                new Imaging.Tone(copy).apply(result,()->seq!=request);
                Bitmap ready=result;
                ui.post(()->{
                    if(seq!=request){ ready.recycle();return; }
                    showFrame(input,ready);
                });
            }catch(CancellationException stop){if(result!=null)result.recycle();}
            catch(OutOfMemoryError oom){
                if(result!=null)result.recycle();
                if(!fast) ui.post(()->{
                    if(seq!=request)return;
                    if(input==pendingDetail) {
                        pendingDetail=null;
                        sourceSide=Integer.MAX_VALUE;
                        render(false);
                    } else if(input!=base) renderQuickOnly();
                    else toast("预览内存不足，请切换照片后重试");
                });
                else ui.post(()->toast("预览内存不足，请切换照片后重试"));
            }
        });
        if(fast)ui.postDelayed(polish,160);
    }
    private void renderQuickOnly() {
        render(true);
        ui.removeCallbacks(polish);
    }
    private void filterTiles(Shot shot) {
        if(shot.thumb==null || leaving || current()==null)return;
        looks.clear();
        Bitmap thumb=scaled(shot.thumb,118);
        for(int i=0;i<Recipe.LOOKS.length;i++) {
            Recipe p=new Recipe();
            p.look=i;
            Bitmap b=thumb.copy(Bitmap.Config.ARGB_8888,true);
            if(i!=0)new Imaging.Tone(p).apply(b,()->false);
            looks.add(b);
        }
        if(filtering()||tab==PRESETS)panel();
    }
    private void switchTab(int value) {
        if(value==CURVE && tab!=CURVE) {
            if(source==null){toast("请等照片加载完成");return;}
            returnTab=COLOR;
            savedCurves=new Curves(current().curves);
        }
        if(tab==CROP || value==CROP)preview.resetZoom();
        tab=value;
        overlay.setVisibility(tab==CURVE?View.GONE:View.VISIBLE);
        compact();
        navigation();
        panel();
        preview.invalidate();
    }
    private void updateHistory(){
        if(shots.isEmpty() || undoButton==null)return;
        Shot shot=shots.get(index);
        availability(undoButton,!shot.past.isEmpty());
        availability(redoButton,!shot.future.isEmpty());
        availability(resetButton,shot.settings.edited());
    }
    private void availability(View button,boolean available){
        button.setEnabled(available);
        button.setAlpha(available?1f:.3f);
    }
    private void restoreStep(boolean forward){
        if(busy||current()==null)return;
        Shot shot=shots.get(index);
        ArrayDeque<Recipe> from=forward?shot.future:shot.past;
        ArrayDeque<Recipe> to=forward?shot.past:shot.future;
        if(from.isEmpty())return;
        to.addLast(shot.committed);
        shot.committed=from.removeLast();
        shot.settings=new Recipe(shot.committed);
        preview.resetZoom();
        panel();
        render(false);
        changed();
    }
    void changed(){
        if(current()==null)return;
        shots.get(index).commit();
        updateDone();
        updateHistory();
        navigation();
        logos.keySet().removeIf(key->shots.stream().noneMatch(s->s.usesLogo(key)));
        preview.invalidate();
        thumbnails();
    }
    private void reset(){
        if(current()==null)return;
        new AlertDialog.Builder(this).setTitle("重置当前照片的全部调整？")
            .setPositiveButton("重置",(a,b)->{
                shots.get(index).settings=new Recipe();
                preview.resetZoom();
                panel();render(false);changed();
            }).setNegativeButton("取消",null).show();
    }
    private void applyBatch() {
        if(shots.size()<2){toast("没有其他可套用的照片");return;}
        new AlertDialog.Builder(this).setTitle("套用到相册中其他 "+(shots.size()-1)+" 张？")
            .setMessage("用当前照片的滤镜、调色（含曲线）和水印覆盖其他照片的对应设置。每张照片保留自己的构图。")
            .setPositiveButton("套用",(a,b)->{
                for(Shot s:shots)if(s!=shots.get(index)){s.settings.style(current());s.commit();}
                updateDone();thumbnails();toast("已套用到本批次");
            }).setNegativeButton("取消",null).show();
    }
    private TextView chip(LinearLayout row,String name,boolean active,Runnable onClick) {
        TextView v=label(name,13,active?ACCENT:TEXT,true);
        v.setPadding(dp(13),0,dp(13),0);
        v.setBackground(shape(active?FADED:0xff262a31,17,active?0xff437762:0));
        row.addView(v,lp(-2,33));
        gap(row,7);
        action(v,name,onClick);
        return v;
    }
    void compareCurves(boolean original) {
        preview.compareOriginal(original);
    }
    void closeCurves(boolean commit){
        if(tab!=CURVE || current()==null)return;
        if(!commit && savedCurves!=null) {
            current().curves=savedCurves;
            render(false);
        }
        savedCurves=null;
        preview.compareOriginal(false);
        panelOpen=true;
        switchTab(returnTab);
        changed();
    }
    void curveUpdate(Recipe owner,boolean fast) {
        if(current()!=owner||tab!=CURVE||busy)return;
        render(fast);
        if(!fast)preview.invalidate();
    }
    private void refreshHistogram(){
        if(curvePanel==null || base==null)return;
        CurvePanel panel=curvePanel;
        Recipe settings=new Recipe(current());
        settings.curves=new Curves();
        Bitmap photo=base;
        int id=selection;
        small.execute(()->{
            if(id!=selection)return;
            int[][] bins=Imaging.histogram(photo,settings);
            ui.post(()->{if(panel==curvePanel && id==selection)panel.histogram(bins);});
        });
    }
    private void colorGroups(Recipe p){
        LinearLayout tabs=row();
        tabs.setPadding(dp(10),0,dp(10),0);
        String[] groups={"基础","滤镜","曲线"};
        for(int i=0;i<groups.length;i++) {
            int k=i;
            boolean selected=i==colorGroup;
            boolean edited=i==2?p.curves.edited():i==1?p.look!=0&&p.strength>0:
                    Arrays.stream(p.tune).anyMatch(v->v!=0);
            LinearLayout button=row();
            button.setGravity(Gravity.CENTER);
            if(selected)button.setBackground(shape(FADED,15,0));
            int tint=selected?ACCENT:SOFT;
            if(i==2){
                button.addView(new Glyph(this,12,tint),lp(16,16));
                gap(button,5);
            }
            button.addView(label(groups[i],13,tint,selected));
            if(edited){
                View dot=new View(this);
                dot.setBackground(shape(ACCENT,3,0));
                gap(button,5);
                button.addView(dot,lp(4,4));
            }
            action(button,groups[i],()->{
                if(k==2){switchTab(CURVE);return;}
                if(colorGroup==k)return;
                colorGroup=k;
                compact();
                panel();
            });
            tabs.addView(button,weight(31));
            if(i<2)gap(tabs,5);
        }
        controls.addView(tabs,lp(-1,39));
    }
    private ColorPresets library;
    private void presetStrip(){
        if(library==null)library=new ColorPresets(this);
        HorizontalScrollView scroll=scroll();
        LinearLayout line=row();
        line.setPadding(dp(12),0,dp(12),0);
        scroll.addView(line);
        controls.addView(scroll,lp(-1,-1));
        LinearLayout save=col();
        save.setGravity(Gravity.CENTER);
        View plus=new Glyph(this,6,ACCENT);
        plus.setBackground(shape(FADED,11,0xff40675c));
        plus.setPadding(dp(16),dp(16),dp(16),dp(16));
        save.addView(plus,lp(65,56));
        space(save,6);
        save.addView(label("保存预设",12,ACCENT,true),lp(-1,18));
        action(save,"保存当前调色为预设",this::savePreset);
        line.addView(save,lp(79,-1));gap(line,6);
        presetCard(line,"原始",new Recipe(),false,scroll);
        for(Map.Entry<String,Recipe> entry:library.custom.entrySet())
            presetCard(line,entry.getKey(),entry.getValue(),true,scroll);
        for(Map.Entry<String,Recipe> entry:library.defaults.entrySet())
            presetCard(line,entry.getKey(),entry.getValue(),false,scroll);
    }
    private void presetCard(LinearLayout line,String name,Recipe style,boolean custom,HorizontalScrollView bar){
        LinearLayout item=col();
        item.setGravity(Gravity.CENTER);
        boolean selected=current().sameColor(style);
        ImageView tile=new ImageView(this);
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setBackground(shape(LINE,10,0));
        tile.setClipToOutline(true);
        tile.setForeground(shape(0,10,selected?ACCENT:0));
        tile.setPadding(dp(2),dp(2),dp(2),dp(2));
        item.addView(tile,lp(69,56));
        space(item,6);
        TextView title=label(name,12,selected?ACCENT:SOFT,true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.END);
        item.addView(title,lp(-1,18));
        action(item,"套用预设 "+name,()->{
            if(current().sameColor(style))return;
            current().colorFrom(style);
            panel();render(false);changed();
        });
        if(custom) {
            item.setOnLongClickListener(v->{
                new AlertDialog.Builder(this).setTitle("删除预设「"+name+"」？")
                    .setMessage("已套用的照片会保留当前效果。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("删除",(dialog,k)->{library.remove(name);panel();}).show();
                return true;
            });
        }
        line.addView(item,lp(79,-1));gap(line,6);
        if(selected)center(bar,item);
        Bitmap thumb=shots.get(index).thumb;
        if(thumb==null)return;
        if(!style.colorChanged()){tile.setImageBitmap(thumb);return;}
        int id=selection;
        small.execute(()->{
            if(id!=selection)return;
            Bitmap sample=thumb.copy(Bitmap.Config.ARGB_8888,true);
            try {
                new Imaging.Tone(style).apply(sample,()->selection!=id);
                ui.post(()->{if(!leaving&&id==selection&&tile.isAttachedToWindow())tile.setImageBitmap(sample);});
            }catch(CancellationException stop){sample.recycle();}
        });
    }
    private void savePreset(){
        if(current()==null || !current().colorChanged()){
            toast("先在调色里调整照片，再保存预设");
            return;
        }
        Recipe style=new Recipe();
        style.colorFrom(current());
        EditText input=new EditText(this);
        input.setHint("预设名称");
        input.setText("我的预设 "+(library.custom.size()+1));
        input.setSelectAllOnFocus(true);
        input.setSingleLine();
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        FrameLayout box=new FrameLayout(this);
        box.setPadding(dp(20),dp(6),dp(20),0);box.addView(input);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("保存预设")
            .setMessage("保存基础调色、滤镜和曲线，长按自定义预设可删除。")
            .setView(box).setPositiveButton("保存",null).setNegativeButton("取消",null).show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
            String name=input.getText().toString().trim();
            if(name.isEmpty()){input.setError("请填写名称");return;}
            if(name.equals("原始")||library.defaults.containsKey(name)){input.setError("请换个名称");return;}
            if(library.custom.containsKey(name)){
                new AlertDialog.Builder(this).setTitle("覆盖预设「"+name+"」？")
                    .setPositiveButton("覆盖",(a,b)->{publishPreset(name,style);dialog.dismiss();})
                    .setNegativeButton("取消",null).show();
            } else {
                publishPreset(name,style);
                dialog.dismiss();
            }
        });
    }
    private void publishPreset(String name,Recipe style){
        library.save(name,style);
        panel();
        toast("已保存到本机");
    }
    private void panel(){
        Recipe p=current();
        if(p==null)return;
        controls.removeAllViews();
        if(curvePanel!=null)stage.removeView(curvePanel);
        curvePanel=null;
        if(tab!=CURVE&&!panelOpen)return;
        if(tab==CURVE){
            if(savedCurves==null)savedCurves=new Curves(p.curves);
            curvePanel=new CurvePanel(this,p,curveChannel);
            stage.addView(curvePanel,new FrameLayout.LayoutParams(-1,-1));
            refreshHistogram();
            return;
        }
        LinearLayout line=row();
        line.setPadding(dp(14),0,dp(12),0);
        HorizontalScrollView bar=scroll();
        bar.addView(line);
        if(tab==PRESETS){
            presetStrip();
            return;
        }
        boolean filters=filtering();
        int controlH=controls.getLayoutParams().height;
        if(tab==COLOR)colorGroups(p);
        int lineH=controlH-dp(tab==COLOR?88:53);
        controls.addView(bar,new LinearLayout.LayoutParams(-1,lineH));
        if(filters) {
            for(int i=0;i<Recipe.LOOKS.length;i++) {
                int pos=i;
                LinearLayout item=col();
                item.setGravity(Gravity.CENTER);
                ImageView v=new ImageView(this);
                v.setBackground(shape(LINE,9,0));
                v.setForeground(shape(0,9,i==p.look?ACCENT:0));
                v.setScaleType(ImageView.ScaleType.CENTER_CROP);
                v.setClipToOutline(true);
                if(i<looks.size())v.setImageBitmap(looks.get(i));
                int inset=dp(2);
                v.setPadding(inset,inset,inset,inset);
                item.addView(v,lp(56,Math.min(53,Math.round(lineH/d)-24)));
                space(item,3);
                item.addView(label(Recipe.LOOKS[pos],11,i==p.look?ACCENT:SOFT,true),lp(-1,15));
                action(item,"滤镜 "+Recipe.LOOKS[i],()->{
                    if(pos==6 || p.look==6) p.strength=pos==6?100:75;
                    p.look=pos;
                    if(p.strength==0)p.strength=75;
                    panel();render(false);changed();
                });
                line.addView(item,lp(61,-1));gap(line,4);
                if(i==p.look) center(bar,item);
            }
        } else if(adjusting()) {
            for(int i:PARAMETERS) {
                int k=i;
                TextView v=chip(line,Recipe.ADJUST[i],i==adjust,()->{
                    adjust=k;
                    panel();
                });
                if(adjust==i)center(bar,v);
            }
            chip(line,"滑杆归零",false,()->{
                Arrays.fill(p.tune,0);
                panel();render(false);changed();
            });
        } else if(tab==CROP) {
            chip(line,"↻ 旋转",false,()->{
                if(source==null)return;
                p.turns=(p.turns+1)%4;
                p.fit(source.getWidth(),source.getHeight());
                preview.resetZoom();changed();
            });
            for(int i=0;i<Recipe.RATIOS.length;i++){
                int k=i;
                TextView v=chip(line,Recipe.RATIOS[i],p.ratio==i,()->{
                    if(source==null)return;
                    p.ratio=k;
                    p.fit(source.getWidth(),source.getHeight());
                    preview.resetZoom();panel();changed();
                });
                if(i==p.ratio && i>1)center(bar,v);
            }
            chip(line,"恢复构图",false,()->{
                p.turns=p.ratio=0;p.angle=0;p.crop.set(0,0,1,1);
                preview.resetZoom();panel();changed();
            });
        } else {
            chip(line,"无",!p.mark,()->{p.mark=false;panel();changed();});
            chip(line,"文字",p.mark&&p.logo.isEmpty(),()->textMark(p));
            chip(line,"图片",p.mark&&!p.logo.isEmpty(),()->pick(LOGO));
            if(p.logo.isEmpty())chip(line,p.dark?"黑色":"白色",p.mark,()->{
                p.dark=!p.dark;p.mark=true;panel();changed();
            });
            chip(line,"位置",false,()->position(p));
            chip(line,wmControl==0?"调透明度":"调大小",false,()->{wmControl=1-wmControl;panel();});
        }
        buildSlider(p);
    }
    private void center(HorizontalScrollView bar,View item){
        bar.post(()->bar.scrollTo(Math.max(0,item.getLeft()+item.getWidth()/2-bar.getWidth()/2),0));
    }
    private void textMark(Recipe p){
        EditText input=new EditText(this);
        input.setText(p.label);
        input.setSelectAllOnFocus(true);
        input.setSingleLine(true);
        input.setHint("输入署名");
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(80)});
        FrameLayout container=new FrameLayout(this);
        container.setPadding(dp(22),dp(10),dp(22),0);
        container.addView(input);
        new AlertDialog.Builder(this).setTitle("文字水印").setView(container)
            .setPositiveButton("应用",(a,b)->{
                String s=input.getText().toString().trim();
                if(s.isEmpty()){toast("请输入水印文字");return;}
                p.label=s;p.logo="";p.mark=true;panel();changed();
            }).setNegativeButton("取消",null).show();
    }
    private void position(Recipe p) {
        String[] names={"左上","顶部居中","右上","左侧居中","正中","右侧居中","左下","底部居中","右下"};
        new AlertDialog.Builder(this).setTitle("水印位置").setItems(names,(dialog,k)->{
            p.wx=(k%3)*.5f; p.wy=(k/3)*.5f;p.mark=true;
            panel();changed();
        }).show();
    }
    private void buildSlider(Recipe p) {
        LinearLayout row=row();
        gap(row,14);
        sliderLabel=label("",13,TEXT,true);
        sliderValue=label("",13,ACCENT,true);
        slider=new SeekBar(this);
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(0xff3d434b));
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setSplitTrack(false);
        row.addView(sliderLabel,lp(tab==COLOR && parameter()==Recipe.VIBRANCE?76:60,40));
        row.addView(slider,weight(46));
        row.addView(sliderValue,lp(51,40));
        gap(row,9);
        controls.addView(row,lp(-1,46));
        int low=0,high=100,val;
        String what;
        if(filtering()) {what="强度";val=p.look==0?0:p.strength;}
        else if(adjusting()){
            int k=parameter();
            what=Recipe.ADJUST[k];
            high=k==Recipe.HUE?180:100;
            low=-high;
            val=p.tune[k];
        }
        else if(tab==CROP){what="拉直";low=-150;high=150;val=Math.round(p.angle*10);}
        else if(wmControl==0){what="大小";low=5;high=80;val=p.size;}
        else {what="透明度";val=p.opacity;}
        sliderLabel.setText(what);
        slider.setMin(low);slider.setMax(high);slider.setProgress(val);
        slider.setContentDescription(what);
        if(adjusting()) sliderLabel.setTooltipText(Recipe.TIPS[adjust]);
        sliderValue.setText(valueLabel(val));
        slider.setEnabled((!filtering() || p.look!=0) && (tab!=MARK || p.mark));
        slider.setAlpha(slider.isEnabled()?1:.37f);
        action(sliderValue,"复位"+what,()->{
            if(!slider.isEnabled())return;
            int reset=filtering()?75:tab==MARK?(wmControl==0?24:80):0;
            slider.setProgress(reset);
            setParameter(p,reset,false);
            changed();
        });
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar s,int i,boolean user) {
                if(!user||current()!=p)return;
                setParameter(p,i,tracking);
                if(!tracking)changed();
            }
            @Override public void onStartTrackingTouch(SeekBar s){tracking=true;}
            @Override public void onStopTrackingTouch(SeekBar s){
                tracking=false;
                if(current()!=p)return;
                if(tab==COLOR)render(false);
                changed();
            }
        });
    }
    private String valueLabel(int n) {
        if(tab==CROP)return String.format(Locale.ROOT,"%.1f°",n/10f);
        if(adjusting()){
            if(parameter()==Recipe.EXPOSURE)return String.format(Locale.ROOT,"%+.2f",n/100f);
            return (n>0?"+":"")+n+(parameter()==Recipe.HUE?"°":"");
        }
        return n+"%";
    }
    private void setParameter(Recipe p,int n,boolean fast) {
        if(filtering())p.strength=n;
        if(adjusting())p.tune[parameter()]=n;
        if(tab==CROP)p.angle=n*.1f;
        if(tab==MARK) {if(wmControl==0)p.size=n;else p.opacity=n;}
        sliderValue.setText(valueLabel(n));
        if(tab==COLOR)render(fast);else preview.invalidate();
    }
}
