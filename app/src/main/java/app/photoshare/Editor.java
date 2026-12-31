package app.photoshare;

import android.app.*;
import android.content.*;
import android.content.res.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;


public final class Editor extends Activity {
    static final int PAPER=0xff171a20,BG=0xff0c0e11,TEXT=0xfff1f3f6,SOFT=0xffa3aab6,
            ACCENT=0xff95efd0,FADED=0xff203933,LINE=0xff30343b;
    static final int LOGO=11,IMPORT_LUT=12;
    static final int PRESETS=0,COLOR=1,CROP=2,MARK=3,CURVE=4;
    private static final int FILTERS=5;
    static final int PORTRAIT=6;
    private static final int[] TOOL_IDS={PRESETS,COLOR,PORTRAIT,FILTERS,CROP,MARK};
    private static final int LIGHT=StyleSelection.LIGHT;
    private int colorGroup;
    private boolean filtering(){return tab==FILTERS;}
    private boolean adjusting(){return tab==COLOR && colorGroup!=0;}
    private int lastLight=Recipe.EXPOSURE,lastColor=Recipe.TEMPERATURE;
    private final int[] toolScroll=new int[3];
    private HorizontalScrollView toolBar;
    private boolean normalReel;
    private BatchPicker activePicker;
    private final ArrayDeque<int[]> drafts=new ArrayDeque<>(),redrafts=new ArrayDeque<>();
    private int[] baseline;
    private boolean explainedSwitch;
    private TextView notice;
    private int historyOffset;
    private LinearLayout sessionTools,batchTools;
    private TextView positionLabel,reviewLabel,undoBatchButton,exposureButton;
    private View localUndo,localRedo;
    private final ArrayList<Shot> review=new ArrayList<>();
    private final Map<Shot,Recipe> batchBefore=new HashMap<>();
    private boolean reviewing,keepExposure;
    private List<Shot> reelShots(){return reviewing?review:shots;}
    int curveChannel;
    private CurvePanel curvePanel;
    private int faceGroup;
    private boolean detectingFaces,faceError;
    private TextView resetPortrait;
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
    private static final String[] TOOLS={"预设","调色","人像","滤镜","构图","水印"};
    static final class Shot {
        final Uri uri;
        final String identity, name;
        final Photo photo;
        Recipe initial=new Recipe();
        boolean dirty(){return !settings.same(initial);}
        Recipe settings=new Recipe();
        Bitmap thumb;
        volatile boolean wanted;
        boolean loading;
        // UI thread only. Null = not analysed, an empty list = no faces found.
        List<Faces.Face> faces;
        // Keep only edit parameters, never image copies, in the per-photo timeline.
        Recipe committed=new Recipe();
        final ArrayDeque<Recipe> past=new ArrayDeque<>(),future=new ArrayDeque<>();
        Shot(Uri uri, Photo photo){
            this.uri=uri;
            this.photo=photo;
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
        // Rebase later steps onto the pre-batch snapshot. Undo/redo must not resurrect the style.
        void undoStyle(Recipe before){
            ArrayList<Recipe> timeline=new ArrayList<>(past);
            int cursor=timeline.size();
            timeline.add(committed);
            future.descendingIterator().forEachRemaining(timeline::add);
            int start=timeline.indexOf(before);
            if(start<0 || start+1>=timeline.size())return;
            StyleSelection unchanged=new StyleSelection(before);
            Arrays.fill(unchanged.tune,true);
            Arrays.fill(unchanged.portrait,true);
            unchanged.filter=unchanged.curves=unchanged.watermark=true;
            Recipe previous=null;
            for(int i=start+1;i<timeline.size();i++){
                Recipe next=timeline.get(i);
                if(previous!=null)unchanged.retainUnchanged(previous,next);
                previous=new Recipe(next);
                unchanged.copy(before,next);
            }
            past.clear();
            future.clear();
            committed=timeline.get(cursor);
            settings=new Recipe(committed);
            for(int i=0;i<cursor;i++)if(!timeline.get(i).same(timeline.get(i+1)))past.addLast(timeline.get(i));
            for(int i=timeline.size()-1;i>cursor;i--)if(!timeline.get(i).same(timeline.get(i-1)))future.addLast(timeline.get(i));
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
    private Watermarks watermarks;
    private final Map<String,Bitmap> markSamples=new HashMap<>();
    private final Set<String> sampleLoading=new HashSet<>(),sampleFailed=new HashSet<>();
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final ExecutorService small=Executors.newSingleThreadExecutor();
    private final Handler ui=new Handler(Looper.getMainLooper());
    private Imaging imaging;
    private int index,adjust;
    int tab=COLOR;
    private boolean busy, detailLoading, leaving;
    private volatile long request;
    private volatile int selection, tileGeneration;
    private float d;
    private LinearLayout root,controls,nav;
    private FrameLayout strip;
    private TextView counter;
    private HorizontalScrollView reel;
    private Preview preview;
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
                    if(baseline!=null && shot.identity.equals(focus))shot.committed.tune=baseline.clone();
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
                Bitmap logo=watermarks.load(key);
                ui.post(()->{if(!leaving){logos.put(key,logo);preview.invalidate();}});
            }catch(Exception|OutOfMemoryError ex){ui.post(()->{if(!leaving){logos.remove(key);toast("水印图片无法读取，请重新选择");}});}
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
                        acceptDraft();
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
                Recipe saved=new Recipe(shot.settings);
                if(saved.featuresEdited()&&shot.faces!=null){
                    Faces.Face target=saved.targetFace(shot.faces);
                    if(target!=null)saved.selectFace(shot.faces.indexOf(target),target);
                }
                changes.put(shot.identity,saved.json());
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
        imaging=new Imaging(this);
        watermarks=new Watermarks(this);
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
            colorGroup=saved.getInt("toolGroup");
            normalReel=saved.getBoolean("normalReel",true);
            baseline=saved.getIntArray("baseline");
            lastLight=saved.getInt("lastLight",Recipe.EXPOSURE);
            lastColor=saved.getInt("lastColor",Recipe.TEMPERATURE);
            toolScroll[colorGroup]=saved.getInt("toolScroll");
            if(!saved.containsKey("toolGroup") && tab==COLOR && saved.getInt("colorGroup")==1)tab=FILTERS;
            if(tab==CURVE && saved.containsKey("initialCurves"))
                savedCurves=new Curves(saved.getBundle("initialCurves"));
            curveChannel=saved.getInt("curveChannel");
            faceGroup=saved.getInt("faceGroup",0);
            if(faceGroup<0 || faceGroup>1)faceGroup=0;
            if(saved.containsKey("adjustment")) {
                adjust=saved.getInt("adjustment");
                reelOpen=saved.getBoolean("reelOpen");
                panelOpen=saved.getBoolean("panelOpen",true);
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
        out.putInt("toolGroup",colorGroup);
        out.putBoolean("normalReel",normalReel);
        out.putIntArray("baseline",baseline);
        out.putInt("lastLight",lastLight);
        out.putInt("lastColor",lastColor);
        out.putInt("toolScroll",toolBar==null?0:toolBar.getScrollX());
        if(savedCurves!=null) {
            Bundle first=new Bundle();
            savedCurves.save(first);
            out.putBundle("initialCurves",first);
        }
        out.putInt("curveChannel",curveChannel);
        out.putInt("faceGroup",faceGroup);
        out.putInt("adjustment",adjust);
        out.putBoolean("reelOpen",reelOpen);
        out.putBoolean("panelOpen",panelOpen);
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
        if(activePicker!=null)activePicker.dismiss();
        request++;
        selection++;
        ui.removeCallbacksAndMessages(null);
        small.shutdownNow();
        worker.shutdownNow();
        saves.shutdown();
        if(progress!=null)progress.dismiss();
        super.onDestroy();
    }
    @Override public void onBackPressed(){
        if(adjusting())finishTool(false);
        else if(tab==CURVE)closeCurves(false);
        else discard();
    }
    Recipe current(){return shots.isEmpty()?null:shots.get(index).settings;}
    private int dp(float x){return Math.round(d*x);}
    private LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private LinearLayout.LayoutParams lp(int w,int h){return new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h));}
    private LinearLayout.LayoutParams weight(int h){return new LinearLayout.LayoutParams(0,h<0?h:dp(h),1);}
    private void gap(LinearLayout v,int x){v.addView(new View(this),lp(x,1));}
    private void space(LinearLayout v,int h){v.addView(new View(this),lp(1,h));}
    private void fill(LinearLayout l){l.addView(new View(this),new LinearLayout.LayoutParams(-1,0,1));}
    GradientDrawable shape(int color,float radius,int line) {
        GradientDrawable s=new GradientDrawable();
        s.setCornerRadius(dp(radius)); s.setColor(color);
        if(line!=0)s.setStroke(dp(1.5f),line);
        return s;
    }
    TextView label(String t,int size,int color,boolean bold) {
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
                .setType(kind==IMPORT_LUT?"*/*":"image/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        try{ startActivityForResult(intent,kind); }
        catch(ActivityNotFoundException failure){toast("未找到可用的文件选择器");}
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
        if(kind==IMPORT_LUT){
            importLut(uris.iterator().next());
            return;
        }
        if(kind==LOGO && current()!=null) {
            Uri uri=uris.iterator().next();
            Shot target=shots.get(index);
            if(progress!=null)progress.dismiss();
            progress=new AlertDialog.Builder(this).setMessage("正在导入水印…").setCancelable(false).show();
            small.execute(()->{
                Bitmap bm=null;
                try {
                    String key=watermarks.importImage(uri);
                    bm=watermarks.load(key);
                    Bitmap ready=bm;
                    ui.post(()->{
                        if(leaving)return;
                        progress.dismiss();
                        if(current()!=target.settings){ready.recycle();return;}
                        logos.put(key,ready);
                        Recipe p=current();
                        p.logo=key;p.mark=true;
                        panel();changed();
                        toast("已导入水印「"+watermarks.name(key)+"」");
                    });
                }catch(Exception|OutOfMemoryError ex){
                    if(bm!=null)bm.recycle();
                    String message=ex instanceof java.io.IOException?ex.getMessage():null;
                    ui.post(()->{
                        if(leaving)return;
                        progress.dismiss();
                        toast(message==null?"水印图片读取失败":message);
                    });
                }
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
                int pos=reelShots().indexOf(shot);
                ImageView tile=tiles.get(pos);
                if(tile!=null)tile.setImageBitmap(result);
                if(shot==shots.get(index)){cover.setImageBitmap(result);filterTiles(shot);}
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
        sessionTools=row();
        sessionTools.setBackground(shape(0xe5101318,18,0x36ffffff));
        positionLabel=label("",12,TEXT,true);
        action(positionLabel,"展开或收起照片列表",this::toggleReel);
        sessionTools.addView(positionLabel,lp(70,40));
        localUndo=icon(13,"撤销调整",TEXT,()->restoreStep(false));
        localRedo=icon(14,"重做调整",TEXT,()->restoreStep(true));
        sessionTools.addView(localUndo,lp(41,40));
        sessionTools.addView(localRedo,lp(41,40));
        overlay.addView(sessionTools,new FrameLayout.LayoutParams(-2,dp(40),Gravity.START|Gravity.BOTTOM));

        batchTools=row();
        batchTools.setBackground(shape(0xf0171a20,12,LINE));
        reviewLabel=label("",12,ACCENT,true);
        action(reviewLabel,"切换本组和全部照片",this::toggleReview);
        batchTools.addView(reviewLabel,weight(40));
        exposureButton=label("逐张调曝光",12,TEXT,true);
        action(exposureButton,"从首张目标照片开始调曝光",this::reviewExposure);
        batchTools.addView(exposureButton,weight(40));
        undoBatchButton=label("撤销本次套用",12,TEXT,true);
        action(undoBatchButton,"撤销本次套用",this::undoBatch);
        batchTools.addView(undoBatchButton,weight(40));
        FrameLayout.LayoutParams batchLp=new FrameLayout.LayoutParams(-1,dp(40),Gravity.TOP);
        batchLp.setMargins(dp(8),dp(6),dp(8),0);
        overlay.addView(batchTools,batchLp);
        notice=label("",13,TEXT,true);
        notice.setBackground(shape(0xe8171a20,12,LINE));
        notice.setPadding(dp(14),0,dp(14),0);
        notice.setVisibility(View.GONE);
        overlay.addView(notice,new FrameLayout.LayoutParams(-2,dp(36),Gravity.CENTER_HORIZONTAL|Gravity.TOP));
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
        if(adjusting()){
            TextView cancel=label("×",25,TEXT,false);
            action(cancel,"取消当前照片的本次调整",()->finishTool(false));
            nav.addView(cancel,lp(60,-1));
            nav.addView(label(colorGroup==LIGHT?"光影":"色彩",15,TEXT,true),weight(-1));
            TextView accept=label("✓",23,ACCENT,true);
            action(accept,"确认当前照片的调整",()->finishTool(true));
            nav.addView(accept,lp(60,-1));
            return;
        }
        for(int i=0;i<TOOLS.length;i++) {
            int k=TOOL_IDS[i];
            boolean active=panelOpen&&tab==k;
            LinearLayout button=col();
            button.setGravity(Gravity.CENTER);
            TextView name=label(TOOLS[i],15,active?ACCENT:SOFT,active);
            button.addView(name,lp(-1,26));
            space(button,4);
            boolean edited=k==FILTERS?p.filterEdited():k==COLOR?hasTone(p):k==CROP?p.turns!=0||p.angle!=0||
                    !p.crop.equals(new RectF(0,0,1,1)):k==MARK?p.mark:k==PORTRAIT&&p.faceEdited();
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
        header.setVisibility(curve||adjusting()?View.GONE:View.VISIBLE);
        sessionTools.setVisibility(adjusting()?View.VISIBLE:View.GONE);
        FrameLayout.LayoutParams toolsLp=(FrameLayout.LayoutParams)sessionTools.getLayoutParams();
        toolsLp.setMargins(dp(reelOpen?8:72),0,0,dp(reelOpen?74:12));
        sessionTools.setLayoutParams(toolsLp);
        controls.setVisibility(curve||!panelOpen?View.GONE:View.VISIBLE);
        nav.setVisibility(visible);
        reel.setVisibility(reelOpen?View.VISIBLE:View.GONE);
        caret.setRotation(reelOpen?180:0);
        rollToggle.setContentDescription(reelOpen?"收起照片列表":"展开照片列表");
        updateBatchBar();
        FrameLayout.LayoutParams frame=(FrameLayout.LayoutParams)preview.getLayoutParams();
        int bottom=curve?dp(CurvePanel.BAR_HEIGHT):0;
        if(frame.bottomMargin!=bottom){
            frame.bottomMargin=bottom;
            preview.requestLayout();
        }
        boolean shortScreen=height>0 && height<dp(540);
        int panelHeight=dp(tab==PRESETS?100:filtering()?(shortScreen?108:127):
                tab==MARK?(shortScreen?148:158):tab==PORTRAIT?(shortScreen?144:faceGroup==0?224:264):
                tab!=COLOR?104:!adjusting()?76:whiteBalance()?142:96);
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
    private int reelStart(){return dp(reviewing||excluded.isEmpty()?6:57);}
    private void centerReel(){
        if(!reelOpen){bindVisibleTiles();return;}
        reel.post(()->{
            if(leaving||shots.isEmpty())return;
            int center=reelStart()+(reviewing?review.indexOf(shots.get(index)):index)*dp(52)+dp(23);
            reel.scrollTo(Math.max(0,center-reel.getWidth()/2),0);
            bindVisibleTiles();
        });
    }
    private void thumbnails(){
        strip.setMinimumWidth(reelStart()+reelShots().size()*dp(52)+dp(1));
        firstTile=lastTile=-1;
        tiles.clear();
        strip.removeAllViews();
        if(!reviewing&&!excluded.isEmpty()){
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
        List<Shot> visibleShots=reelShots();
        int first=reelOpen?Math.min(visibleShots.size(),Math.max(0,reel.getScrollX()/dp(52)-3)):0;
        int end=reelOpen?Math.min(visibleShots.size(),(reel.getScrollX()+reel.getWidth())/dp(52)+3):0;
        if(firstTile==first && lastTile==end)return;
        firstTile=first;
        lastTile=end;
        Shot selected=shots.get(index);
        Set<Shot> visible=new HashSet<>(visibleShots.subList(first,end));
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
            Shot shot=visibleShots.get(pos);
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
        box.setBackground(shape(BG,10,shots.get(index)==shot?ACCENT:0));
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
        int target=reviewing?shots.indexOf(shot):pos;
        action(box,"第 "+(target+1)+" 张，"+shot.name,()->{
            if(index!=target) {
                if(acceptDraft()&&!explainedSwitch){
                    showNotice("已保留第 "+(index+1)+" 张调整");
                    explainedSwitch=true;
                }
                select(target);
            } else if(source==null){
                acceptDraft();
                select(target);
            }
        });
        if(!reviewing)box.setOnLongClickListener(v->{remove(target);return true;});
        FrameLayout.LayoutParams size=new FrameLayout.LayoutParams(dp(47),dp(47),Gravity.CENTER_VERTICAL);
        size.leftMargin=reelStart()+pos*dp(52);
        strip.addView(box,size);
        tiles.put(pos,tile);
    }
    private void remove(int pos){
        new AlertDialog.Builder(this).setTitle("移除照片并放弃它的本次修改？")
            .setNegativeButton("取消",null).setPositiveButton("移除",(a,b)->{
                acceptDraft();
                Shot removed=shots.remove(pos);
                batchBefore.remove(removed);
                review.remove(removed);
                if(review.size()<2){
                    reviewing=false;
                    review.clear();
                }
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
        if(adjusting() && toolBar!=null)toolScroll[colorGroup]=toolBar.getScrollX();
        index=pos;
        if(adjusting()){
            beginDraft();
            if(!Arrays.equals(baseline,current().tune))rememberDraft();
        }
        restoreLogo(current());
        int id=++selection;
        ++request;

        detailLoading=false;
        message="正在读取照片…";
        base=source=graded=pendingDetail=null;
        looks.clear();
        detectingFaces=faceError=false;
        sourceSide=0;
        preview.resetZoom();
        overlay.setVisibility(tab==CURVE?View.GONE:View.VISIBLE);
        updateDone();
        counter.setText((pos+1)+" / "+shots.size());
        updateBatchBar();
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
                    if(panelOpen&&(tab==PORTRAIT||tab==PRESETS))panel();
                    refreshHistogram();
                    render(false);
                    preview.invalidate();
                });
            }catch(Exception|OutOfMemoryError ex) {
                ui.post(()->{
                    if(id!=selection)return;

                    message="读取失败，点缩略图重试";
                    if(tab==PORTRAIT&&panelOpen)panel();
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
        if(p.faceEdited())ensureFaces();
        List<Faces.Face> faceSnapshot=faceList();
        if(!p.colorChanged() && (!p.faceEdited()||faceSnapshot.isEmpty())) {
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
                imaging.adjust(result,copy,faceSnapshot,()->seq!=request);
                Bitmap ready=result;
                ui.post(()->{
                    if(seq!=request){ ready.recycle();return; }
                    showFrame(input,ready);
                });
            }catch(CancellationException stop){if(result!=null)result.recycle();}
            catch(java.io.IOException missing){
                if(result!=null)result.recycle();
                ui.post(()->{
                    if(seq!=request || leaving)return;
                    showFrame(input,null);
                    toast(missing.getMessage());
                });
            }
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
            if(i!=0)new Imaging.Tone(p,null).apply(b,()->false);
            looks.add(b);
        }
        if(filtering()||tab==PRESETS||tab==MARK)panel();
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
        availability(localUndo,!drafts.isEmpty() || !shot.past.isEmpty());
        availability(localRedo,!redrafts.isEmpty() || (drafts.isEmpty() && !shot.future.isEmpty()));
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
        if(adjusting()){
            ArrayDeque<int[]> from=forward?redrafts:drafts;
            if(!from.isEmpty()){
                (forward?drafts:redrafts).addLast(from.removeLast());
                current().tune=(drafts.isEmpty()?baseline:drafts.peekLast()).clone();
                panel();render(false);changed();
                return;
            }
            if(forward && !drafts.isEmpty())return;
        }
        ArrayDeque<Recipe> from=forward?shot.future:shot.past;
        if(from.isEmpty())return;
        moveStep(shot,forward);
        if(adjusting()){
            historyOffset+=forward?1:-1;
            redrafts.clear();
            baseline=current().tune.clone();
        }
        restoreLogo(current());
        preview.resetZoom();
        panel();
        render(false);
        changed();
    }
    private void moveStep(Shot shot,boolean forward){
        (forward?shot.past:shot.future).addLast(shot.committed);
        shot.committed=(forward?shot.future:shot.past).removeLast();
        shot.settings=new Recipe(shot.committed);
    }
    void changed(){
        if(current()==null)return;
        if(adjusting()){
            updateHistory();
            updateToolDots();
            thumbnails();
            return;
        }
        shots.get(index).commit();
        if(tab==PORTRAIT&&panelOpen&&resetPortrait!=null)availability(resetPortrait,current().faceEdited());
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
    private void showNotice(String text){
        notice.animate().cancel();
        notice.setText(text);
        notice.setAlpha(1);
        notice.setVisibility(View.VISIBLE);
        FrameLayout.LayoutParams params=(FrameLayout.LayoutParams)notice.getLayoutParams();
        params.topMargin=dp(batchTools.getVisibility()==View.VISIBLE?52:10);
        notice.setLayoutParams(params);
        notice.animate().alpha(0).setStartDelay(1400).setDuration(200)
                .withEndAction(()->notice.setVisibility(View.GONE)).start();
    }
    private void applyBatch(){
        if(shots.size()<2){toast("没有其他可套用的照片");return;}
        List<Shot> targets=new ArrayList<>(shots);
        Shot reference=targets.remove(index);
        BatchPicker picker=new BatchPicker(this,reference,targets,this::applySelection);
        activePicker=picker;
        picker.setOnDismissListener(dialog->activePicker=null);
        picker.show();
        small.execute(()->{
            try{
                PhotoRatings.Snapshot ratings=RatingStore.get(this).forAlbum(album.id()).snapshot();
                ui.post(()->{if(!leaving && picker.isShowing())picker.showRatings(ratings);});
            }catch(RuntimeException ex){
                ui.post(()->{if(!leaving && picker.isShowing())toast("星级读取失败，请手动选择");});
            }
        });
    }
    void bindBatchImage(Shot shot,ImageView view){
        bindBatchImage(shot,view,270);
    }
    void bindBatchImage(Shot shot,ImageView view,int side){
        view.setTag(shot);
        view.setImageBitmap(shot.thumb);
        if(shot.thumb!=null && side==270)return;
        small.execute(()->{
            if(leaving || view.getTag()!=shot)return;
            try{
                Bitmap thumb=imaging.decode(shot.uri,side,side*side,false);
                ui.post(()->{if(!leaving&&view.getTag()==shot)view.setImageBitmap(thumb);});
            }catch(Exception|OutOfMemoryError ignored){}
        });
    }
    private void applySelection(List<Shot> targets,StyleSelection fields){
        acceptDraft();
        if(adjusting())beginDraft();
        Shot reference=shots.get(index);
        review.clear();
        review.add(reference);
        review.addAll(targets);
        batchBefore.clear();
        for(Shot target:targets){
            Recipe before=target.committed;
            fields.copy(reference.settings,target.settings);
            target.commit();
            if(before!=target.committed)batchBefore.put(target,before);
        }
        keepExposure=!fields.tune[Recipe.EXPOSURE];
        reviewing=true;
        overlay.setVisibility(View.VISIBLE);
        reelOpen=true;
        compact();
        changed();
        centerReel();
        showNotice("已套用 "+targets.size()+" 张 · 更新 "+batchBefore.size()+" 张");
    }
    private void updateBatchBar(){
        positionLabel.setText(reviewing?(review.indexOf(shots.get(index))+1)+" / "+review.size():(index+1)+" / "+shots.size());
        positionLabel.setContentDescription("第 "+(index+1)+" 张，共 "+shots.size()+" 张，点击切换照片列表");
        batchTools.setVisibility(review.size()<2 || !reelOpen?View.GONE:View.VISIBLE);
        reviewLabel.setText(reviewing?"全部照片":"查看这组 · "+(review.size()-1));
        exposureButton.setVisibility(keepExposure?View.VISIBLE:View.GONE);
        undoBatchButton.setVisibility(batchBefore.isEmpty()?View.GONE:View.VISIBLE);
    }
    private void toggleReview(){
        reviewing=!reviewing;
        if(reviewing && !review.contains(shots.get(index))){
            acceptDraft();
            select(shots.indexOf(review.get(0)));
        }
        updateBatchBar();
        thumbnails();
        centerReel();
    }
    private void reviewExposure(){
        acceptDraft();
        if(tab==CROP)preview.resetZoom();
        if(!adjusting())normalReel=true;
        if(adjusting() && toolBar!=null)toolScroll[colorGroup]=toolBar.getScrollX();
        toolBar=null;
        reviewing=true;
        colorGroup=LIGHT;
        toolScroll[LIGHT]=0;
        lastLight=adjust=Recipe.EXPOSURE;
        panelOpen=true;
        reelOpen=true;
        tab=COLOR;
        compact();
        select(shots.indexOf(review.get(1)));
    }
    private void undoBatch(){
        acceptDraft();
        for(Map.Entry<Shot,Recipe> entry:batchBefore.entrySet()){
            Shot shot=entry.getKey();
            shot.undoStyle(entry.getValue());
        }
        batchBefore.clear();
        if(adjusting())beginDraft();
        restoreLogo(current());
        updateBatchBar();
        panel();render(false);changed();
        showNotice("已撤销本次套用，保留后续微调");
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
        List<Faces.Face> snapshot=faceList();
        int id=selection;
        small.execute(()->{
            if(id!=selection)return;
            try {
                int[][] bins=imaging.histogram(photo,settings,snapshot);
                ui.post(()->{if(panel==curvePanel && id==selection)panel.histogram(bins);});
            }catch(java.io.IOException error){
                ui.post(()->{if(panel==curvePanel)toast(error.getMessage());});
            }catch(OutOfMemoryError ignored){
                // The histogram is optional on memory-constrained devices.
            }
        });
    }
    private boolean hasTone(Recipe p){
        for(int value:p.tune)if(value!=0)return true;
        return p.curves.edited();
    }
    private void colorGroups(Recipe p){
        LinearLayout tabs=row();
        tabs.setPadding(dp(10),0,dp(10),0);
        String[] groups={"光影","色彩","曲线"};
        for(int i=0;i<groups.length;i++){
            int group=i+1;
            LinearLayout button=row();
            button.setGravity(Gravity.CENTER);
            button.setBackground(shape(PAPER,12,LINE));
            boolean edited=p.curves.edited();
            if(group!=3){
                edited=false;
                for(int k:StyleSelection.parameters(group))if(p.tune[k]!=0)edited=true;
            }
            button.addView(new Glyph(this,i==2?12:i==0?1:0,edited?ACCENT:TEXT),lp(19,19));
            gap(button,7);
            button.addView(label(groups[i],14,TEXT,true),lp(-2,32));
            if(edited){
                View dot=new View(this);
                dot.setBackground(shape(ACCENT,3,0));
                gap(button,5);
                button.addView(dot,lp(5,5));
            }
            action(button,groups[i],()->{
                if(group==3)switchTab(CURVE);
                else startTool(group);
            });
            tabs.addView(button,weight(48));
            if(i<2)gap(tabs,8);
        }
        controls.addView(tabs,lp(-1,76));
    }
    private void startTool(int group){
        normalReel=reelOpen;
        reelOpen=false;
        colorGroup=group;
        adjust=group==LIGHT?lastLight:lastColor;
        beginDraft();
        switchTab(COLOR);
        updateHistory();
    }
    private void beginDraft(){
        historyOffset=0;
        drafts.clear();
        redrafts.clear();
        if(baseline==null)baseline=current().tune.clone();
    }
    private void rememberDraft(){
        int[] previous=drafts.isEmpty()?baseline:drafts.peekLast();
        if(Arrays.equals(previous,current().tune))return;
        if(drafts.size()>=60)drafts.removeFirst();
        drafts.addLast(current().tune.clone());
        redrafts.clear();
    }
    private boolean acceptDraft(){
        if(!adjusting()||baseline==null)return false;
        boolean edited=!Arrays.equals(baseline,current().tune);
        shots.get(index).commit();
        baseline=null;
        drafts.clear();
        redrafts.clear();
        return edited;
    }
    private void finishTool(boolean accept){
        if(accept)acceptDraft();
        else {
            // Undo/redo may have crossed the tool entry point. Cancel restores that cursor too.
            Shot shot=shots.get(index);
            while(historyOffset!=0){
                moveStep(shot,historyOffset<0);
                historyOffset+=historyOffset<0?1:-1;
            }
            shot.settings=new Recipe(shot.committed);
            restoreLogo(current());
            baseline=null;
            drafts.clear();
            redrafts.clear();
            render(false);
        }
        toolScroll[colorGroup]=toolBar.getScrollX();
        colorGroup=0;
        reelOpen=normalReel;
        switchTab(COLOR);
        changed();
        centerReel();
    }
    private boolean whiteBalance(){return adjusting() && adjust==Recipe.TEMPERATURE;}
    private final Map<Integer,TextView> toolLabels=new HashMap<>();
    private void updateToolDots(){
        for(Map.Entry<Integer,TextView> entry:toolLabels.entrySet()){
            int k=entry.getKey();
            boolean wb=k==Recipe.TEMPERATURE;
            boolean edited=current().tune[k]!=0 || (wb&&current().tune[Recipe.TINT]!=0);
            entry.getValue().setText((wb?"白平衡":Recipe.ADJUST[k])+(edited?" ·":""));
        }
    }
    private void tuningPanel(Recipe p){
        if(toolBar!=null)toolScroll[colorGroup]=toolBar.getScrollX();
        toolBar=scroll();
        HorizontalScrollView bar=toolBar;
        LinearLayout line=row();
        line.setPadding(dp(12),0,dp(12),0);
        bar.addView(line);
        toolLabels.clear();
        buildSlider(p,adjust);
        if(whiteBalance())buildSlider(p,Recipe.TINT);
        controls.addView(bar,lp(-1,50));
        for(int k:StyleSelection.parameters(colorGroup)){
            if(k==Recipe.TINT)continue;
            String name=k==Recipe.TEMPERATURE?"白平衡":Recipe.ADJUST[k];
            TextView item=chip(line,name,adjust==k,()->{
                if(adjust==k)return;
                adjust=k;
                if(colorGroup==LIGHT)lastLight=k;
                else lastColor=k;
                compact();panel();
                View active=toolLabels.get(k);
                HorizontalScrollView next=toolBar;
                next.post(()->{
                    int left=active.getLeft()-dp(10),right=active.getRight()+dp(10);
                    if(left<next.getScrollX())next.scrollTo(left,0);
                    else if(right>next.getScrollX()+next.getWidth())next.scrollTo(right-next.getWidth(),0);
                });
            });
            toolLabels.put(k,item);
        }
        chip(line,"本组归零",false,()->{
            for(int k:StyleSelection.parameters(colorGroup))p.tune[k]=0;
            rememberDraft();
            panel();render(false);changed();
        });
        updateToolDots();
        bar.post(()->bar.scrollTo(toolScroll[colorGroup],0));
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
        action(save,"保存当前调色或人像为预设",this::savePreset);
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
        boolean selected=current().sameColor(style) && current().sameBeauty(style);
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
        action(item,"套用预设 "+name+(style.faceEdited()?"（含人像）":""),()->{
            if(current().sameColor(style) && current().sameBeauty(style))return;
            current().colorFrom(style);
            current().beautyFrom(style);
            if(style.faceEdited()&&shots.get(index).faces!=null&&faceList().isEmpty())
                showNotice("未检测到人脸，已跳过人像调整");
            panel();render(false);changed();
        });
        if(custom) {
            item.setOnLongClickListener(v->{
                new AlertDialog.Builder(this).setTitle("删除预设「"+name+"」？")
                    .setMessage("已套用的照片保留当前效果。使用该预设的相册会关闭自动修图。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("删除",(dialog,k)->{library.remove(name);panel();}).show();
                return true;
            });
        }
        line.addView(item,lp(79,-1));gap(line,6);
        if(selected)center(bar,item);
        Bitmap thumb=shots.get(index).thumb;
        if(thumb==null)return;
        if(!style.colorChanged() && !style.faceEdited()){tile.setImageBitmap(thumb);return;}
        renderTile(tile,style,thumb);
    }
    private void renderTile(ImageView tile,Recipe style,Bitmap thumb){
        // Discard stale card requests before parsing another large LUT.
        int generation=tileGeneration;
        if(style.faceEdited())ensureFaces();
        Recipe copy=new Recipe(style);
        copy.targetFrom(current());
        List<Faces.Face> snapshot=faceList();
        small.execute(()->{
            if(generation!=tileGeneration || leaving)return;
            Bitmap sample=null;
            try {
                sample=thumb.copy(Bitmap.Config.ARGB_8888,true);
                imaging.adjust(sample,copy,snapshot,()->tileGeneration!=generation);
                Bitmap ready=sample;
                ui.post(()->{
                    if(!leaving&&generation==tileGeneration&&tile.isAttachedToWindow())tile.setImageBitmap(ready);
                    else ready.recycle();
                });
            }catch(java.io.IOException|CancellationException|OutOfMemoryError error){
                if(sample!=null)sample.recycle();
            }
        });
    }
    private void savePreset(){
        if(current()==null || (!current().colorChanged() && !current().faceEdited())){
            toast("先调整调色或人像，再保存预设");
            return;
        }
        Recipe style=new Recipe();
        style.colorFrom(current());
        style.beautyFrom(current());
        EditText input=new EditText(this);
        input.setHint("预设名称");
        input.setText("我的预设 "+(library.custom.size()+1));
        input.setSelectAllOnFocus(true);
        input.setSingleLine();
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(24)});
        FrameLayout box=new FrameLayout(this);
        box.setPadding(dp(20),dp(6),dp(20),0);box.addView(input);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("保存预设")
            .setMessage("保存调色、滤镜、曲线和人像。可在拍摄页选择此预设自动修图。")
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
    String filterName(Recipe p){
        return p.lut.isEmpty()?Recipe.LOOKS[p.look]:imaging.luts.name(p.lut);
    }
    private void importLut(Uri uri){
        if(busy)return;
        progress=new AlertDialog.Builder(this).setMessage("正在读取并校验 LUT…")
                .setCancelable(false).show();
        Shot target=shots.isEmpty()?null:shots.get(index);
        small.execute(()->{
            try{
                String key=imaging.luts.importCube(uri);
                ui.post(()->{
                    if(leaving)return;
                    progress.dismiss();
                    if(current()!=null && shots.get(index)==target && filtering() && !busy)chooseFilter(current(),0,key);
                    else if(filtering() && current()!=null)panel();
                    toast("已导入滤镜「"+imaging.luts.name(key)+"」");
                });
            }catch(Exception|OutOfMemoryError failure){
                String message=failure instanceof java.io.IOException?failure.getMessage():null;
                ui.post(()->{
                    if(leaving)return;
                    progress.dismiss();
                    toast(message==null?"导入失败，请检查文件权限和剩余空间":message);
                });
            }
        });
    }
    private void chooseFilter(Recipe p,int look,String lut){
        if(p!=current())return;
        if(p.look==look && p.lut.equals(lut) && p.strength>0)return;
        if(!lut.isEmpty() || look==6)p.strength=100;
        else if(!p.lut.isEmpty() || p.look==6 || p.strength==0)p.strength=75;
        p.lut=lut;
        p.look=look;
        panel();render(false);changed();
    }
    private void filterStrip(LinearLayout line,HorizontalScrollView bar,Recipe p,int height){
        int side=Math.min(53,Math.round(height/d)-24);
        LinearLayout add=col();
        add.setGravity(Gravity.CENTER);
        View plus=new Glyph(this,6,ACCENT);
        plus.setPadding(dp(12),dp(10),dp(12),dp(10));
        plus.setBackground(shape(FADED,9,0xff40675c));
        add.addView(plus,lp(56,side));
        space(add,3);
        add.addView(label("导入 LUT",11,ACCENT,true),lp(-1,15));
        action(add,"导入 .cube 滤镜",()->pick(IMPORT_LUT));
        line.addView(add,lp(64,-1));gap(line,5);
        filterCard(line,bar,p,side,0,"",Recipe.LOOKS[0]);
        for(Map.Entry<String,String> entry:imaging.luts.entries().entrySet())
            filterCard(line,bar,p,side,0,entry.getKey(),entry.getValue());
        for(int i=1;i<Recipe.LOOKS.length;i++)filterCard(line,bar,p,side,i,"",Recipe.LOOKS[i]);
    }
    private void filterCard(LinearLayout line,HorizontalScrollView bar,Recipe p,int side,int look,String key,String name){
        boolean selected=p.look==look && key.equals(p.lut);
        LinearLayout item=col();
        item.setGravity(Gravity.CENTER);
        ImageView tile=new ImageView(this);
        tile.setBackground(shape(LINE,9,0));
        tile.setForeground(shape(0,9,selected?ACCENT:0));
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setClipToOutline(true);
        int inset=dp(2);
        tile.setPadding(inset,inset,inset,inset);
        item.addView(tile,lp(56,side));
        space(item,3);
        TextView caption=label(name,11,selected?ACCENT:SOFT,true);
        caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        caption.setSingleLine();
        item.addView(caption,lp(-1,15));
        action(item,"滤镜 "+name,()->chooseFilter(p,look,key));
        if(key.isEmpty()){
            if(look<looks.size())tile.setImageBitmap(looks.get(look));
        }else{
            Bitmap thumb=shots.get(index).thumb;
            if(thumb!=null){
                Recipe style=new Recipe();
                style.lut=key;
                style.strength=100;
                renderTile(tile,style,thumb);
            }
            item.setOnLongClickListener(v->{
                new AlertDialog.Builder(this).setTitle("从滤镜栏移除「"+name+"」？")
                    .setMessage("本机会保留预设和已修照片使用的 LUT。重新导入同一文件可恢复显示。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("移除",(dialog,k)->{imaging.luts.hide(key);panel();}).show();
                return true;
            });
        }
        line.addView(item,lp(key.isEmpty()?61:78,-1));gap(line,4);
        if(selected && (look!=0 || !key.isEmpty()))center(bar,item);
    }
    private void panel(){
        tileGeneration++;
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
        if(tab==PORTRAIT){
            portraitPanel(p);
            return;
        }
        boolean filters=filtering();
        int controlH=controls.getLayoutParams().height;
        if(adjusting()){tuningPanel(p);return;}
        toolBar=null;
        if(tab==COLOR){colorGroups(p);return;}
        int lineH=controlH-dp(tab==MARK?84:53);
        controls.addView(bar,new LinearLayout.LayoutParams(-1,lineH));
        if(filters) {
            filterStrip(line,bar,p,lineH);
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
            markStrip(line,bar,p,lineH);
        }
        if(tab==MARK){
            buildSlider(p,-1,0);
            buildSlider(p,-1,1);
        } else buildSlider(p,-1);
    }
    private void center(HorizontalScrollView bar,View item){
        bar.post(()->bar.scrollTo(Math.max(0,item.getLeft()+item.getWidth()/2-bar.getWidth()/2),0));
    }
    String watermarkName(Recipe p){
        return p.logo.isEmpty()?"未启用":watermarks.name(p.logo);
    }
    private void markStrip(LinearLayout line,HorizontalScrollView bar,Recipe p,int height){
        int side=Math.min(53,Math.round(height/d)-24);
        LinearLayout add=col();
        add.setGravity(Gravity.CENTER);
        View plus=new Glyph(this,6,ACCENT);
        plus.setPadding(dp(12),dp(10),dp(12),dp(10));
        plus.setBackground(shape(FADED,9,0xff40675c));
        add.addView(plus,lp(56,side));
        space(add,3);
        add.addView(label("导入水印",11,ACCENT,true),lp(-1,15));
        action(add,"导入图片水印",()->pick(LOGO));
        line.addView(add,lp(64,-1));gap(line,5);
        markCard(line,bar,p,side,null,"无",false);
        Map<String,String> entries=new LinkedHashMap<>(watermarks.entries());
        if(p.mark && !p.logo.isEmpty() && !entries.containsKey(p.logo))
            entries.put(p.logo,watermarkName(p));
        for(Map.Entry<String,String> entry:entries.entrySet())
            markCard(line,bar,p,side,entry.getKey(),entry.getValue(),watermarks.imported(entry.getKey()));
        positionCard(line,p,side);
    }
    private void markCard(LinearLayout line,HorizontalScrollView bar,Recipe p,int side,String key,String name,boolean removable){
        boolean selected=key==null?!p.mark:p.mark&&key.equals(p.logo);
        LinearLayout item=col();
        item.setGravity(Gravity.CENTER);
        ImageView tile=new ImageView(this);
        tile.setBackground(shape(LINE,9,0));
        tile.setForeground(shape(0,9,selected?ACCENT:0));
        tile.setScaleType(ImageView.ScaleType.CENTER_CROP);
        tile.setClipToOutline(true);
        item.addView(tile,lp(56,side));
        space(item,3);
        TextView caption=label(name,11,selected?ACCENT:SOFT,true);
        caption.setEllipsize(android.text.TextUtils.TruncateAt.END);
        item.addView(caption,lp(-1,15));
        action(item,key==null?"不使用水印":"水印 "+name,()->{
            if(key==null){if(p.mark){p.mark=false;panel();changed();}}
            else chooseMark(p,key);
        });
        if(removable){
            item.setOnLongClickListener(v->{
                new AlertDialog.Builder(this).setTitle("从水印栏移除「"+name+"」？")
                    .setMessage("本机会保留已修照片使用的水印图片。重新导入同一文件可恢复显示。")
                    .setNegativeButton("取消",null)
                    .setPositiveButton("移除",(dialog,k)->{watermarks.hide(key);panel();}).show();
                return true;
            });
        }
        line.addView(item,lp(key==null?61:76,-1));gap(line,4);
        if(selected)center(bar,item);
        if(key==null){tile.setImageBitmap(markNoneImage(side));return;}
        Bitmap sample=markSamples.get(key);
        if(sample==null){loadMarkSample(key);return;}
        tile.setImageBitmap(markSwatch(sample,side));
    }
    // Cards preview the mark itself, never the photo being edited.
    private Bitmap markSwatch(Bitmap mark,int side){
        int w=Math.max(1,dp(56)),h=Math.max(1,dp(side));
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        // A light mark needs a dark plate and vice versa; pick from the mark's own opaque pixels.
        c.drawColor(markTone(mark)<136?0xffcfd4db:0xff3d434d);
        float pad=Math.max(dp(4),Math.min(w,h)*.1f);
        float fit=Math.min((w-2*pad)/mark.getWidth(),(h-2*pad)/mark.getHeight());
        float mw=mark.getWidth()*fit,mh=mark.getHeight()*fit;
        float left=(w-mw)/2f,top=(h-mh)/2f;
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
        c.drawBitmap(mark,null,new RectF(left,top,left+mw,top+mh),paint);
        return out;
    }
    private Bitmap markNoneImage(int side){
        int w=Math.max(1,dp(56)),h=Math.max(1,dp(side));
        Bitmap out=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(out);
        c.drawColor(LINE);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeWidth(Math.max(dp(1.4f),Math.min(w,h)*.05f));
        paint.setColor(SOFT);
        float size=Math.min(w,h)*.40f,cx=w/2f,cy=h/2f;
        c.drawRoundRect(cx-size/2,cy-size/2,cx+size/2,cy+size/2,size*.28f,size*.28f,paint);
        c.drawLine(cx-size*.82f,cy+size*.82f,cx+size*.82f,cy-size*.82f,paint);
        return out;
    }
    private static int markTone(Bitmap mark){
        // Opaque core pixels describe the mark's colour; soft shadow or halo pixels are ignored first.
        int[] floors={240,180,0};
        for(int floor:floors){
            long total=0;int weight=0;
            int stepX=Math.max(1,mark.getWidth()/32),stepY=Math.max(1,mark.getHeight()/32);
            for(int y=0;y<mark.getHeight();y+=stepY){
                for(int x=0;x<mark.getWidth();x+=stepX){
                    int argb=mark.getPixel(x,y);
                    int alpha=argb>>>24;
                    if(alpha<floor)continue;
                    int r=(argb>>16)&255,g=(argb>>8)&255,b=argb&255;
                    total+=(long)((r*54+g*183+b*19)>>8)*alpha;
                    weight+=alpha;
                }
            }
            if(weight>0)return (int)(total/weight);
        }
        return 255;
    }
    private void loadMarkSample(String key){
        if(key==null || markSamples.containsKey(key) || sampleFailed.contains(key) || !sampleLoading.add(key))return;
        small.execute(()->{
            Bitmap result=null;
            try{result=watermarks.load(key,512,512L*512);}
            catch(Exception|OutOfMemoryError ignored){}
            Bitmap loaded=result;
            ui.post(()->{
                sampleLoading.remove(key);
                if(loaded==null){
                    sampleFailed.add(key);
                } else if(leaving){
                    loaded.recycle();return;
                } else markSamples.put(key,loaded);
                if(!leaving && tab==MARK && panelOpen && !shots.isEmpty())panel();
            });
        });
    }
    private void chooseMark(Recipe p,String key){
        if(p==current() && p.mark && p.logo.equals(key))return;
        p.logo=key;p.mark=true;
        restoreLogo(p);
        panel();changed();
    }
    private void positionCard(LinearLayout line,Recipe p,int side){
        LinearLayout item=col();
        item.setGravity(Gravity.CENTER);
        FrameLayout tile=new FrameLayout(this);
        tile.setBackground(shape(LINE,9,0));
        tile.setClipToOutline(true);
        LinearLayout grid=col();
        grid.setGravity(Gravity.CENTER);
        int activeX=Math.round(p.wx*2),activeY=Math.round(p.wy*2);
        for(int gy=0;gy<3;gy++){
            LinearLayout r=row();
            r.setGravity(Gravity.CENTER);
            for(int gx=0;gx<3;gx++){
                View dot=new View(this);
                boolean on=gx==activeX&&gy==activeY;
                dot.setBackground(shape(on?ACCENT:0x77ffffff,on?2.5f:1.5f,0));
                LinearLayout.LayoutParams dotLp=lp(on?6:4,on?6:4);
                dotLp.setMargins(dp(2),dp(2),dp(2),dp(2));
                r.addView(dot,dotLp);
            }
            grid.addView(r);
        }
        tile.addView(grid,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        item.addView(tile,lp(56,side));
        space(item,3);
        item.addView(label("位置",11,SOFT,true),lp(-1,15));
        action(item,"调整水印位置",()->{
            if(!p.mark || p.logo.isEmpty()){toast("请先选择水印");return;}
            position(p);
        });
        line.addView(item,lp(61,-1));gap(line,4);
    }
    void markMoved(){
        changed();
        if(tab==MARK && panelOpen)panel();
    }
    private void position(Recipe p) {
        String[] names={"左上","顶部居中","右上","左侧居中","正中","右侧居中","左下","底部居中","右下"};
        new AlertDialog.Builder(this).setTitle("水印位置").setItems(names,(dialog,k)->{
            p.wx=(k%3)*.5f; p.wy=(k/3)*.5f;
            panel();changed();
        }).show();
    }
    private void ensureFaces(){
        if(source==null||shots.isEmpty()||leaving||detectingFaces||faceError)return;
        Shot shot=shots.get(index);
        if(shot.faces!=null)return;
        detectingFaces=true;
        int id=selection;
        small.execute(()->{
            if(id!=selection)return;
            List<Faces.Face> detected;
            try{detected=imaging.detectFaces(shot.uri,()->id!=selection);}
            catch(CancellationException cancelled){return;}
            catch(java.io.IOException|RuntimeException|OutOfMemoryError failure){detected=null;}
            List<Faces.Face> ready=detected;
            ui.post(()->{
                if(leaving||id!=selection)return;
                detectingFaces=false;
                faceError=ready==null;
                shot.faces=ready;
                if(tab==PORTRAIT||tab==PRESETS)panel();
                if(current().faceEdited()){
                    if(faceError)toast("人脸检测失败，请在人像面板重试");
                    else if(ready.isEmpty()&&tab!=PORTRAIT)showNotice("未检测到人脸，已跳过人像调整");
                    refreshHistogram();
                    render(false);
                }
                preview.invalidate();
            });
        });
    }
    boolean facesPickable(){
        if(tab!=PORTRAIT||!panelOpen||source==null)return false;
        List<Faces.Face> faces=faceList();
        return faces.size()>1 || (faces.size()==1&&current().targetFace(faces)==null);
    }
    List<Faces.Face> faceList(){
        List<Faces.Face> list=shots.isEmpty()?null:shots.get(index).faces;
        return list==null?Collections.emptyList():list;
    }
    void selectFace(int choice){
        Recipe p=current();
        List<Faces.Face> faces=faceList();
        if(p==null||choice<0||choice>=faces.size()||p.targetFace(faces)==faces.get(choice))return;
        p.selectFace(choice,faces.get(choice));
        if(p.featuresEdited()){changed();render(false);}
        else shots.get(index).committed.targetFrom(p);
        panel();
        preview.invalidate();
    }
    private SeekBar sliderBar(){
        SeekBar slider=new SeekBar(this);
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(0xff3d434b));
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setSplitTrack(false);
        return slider;
    }
    private void portraitPanel(Recipe p){
        ensureFaces();
        List<Faces.Face> faces=faceList();
        int selected=faces.indexOf(p.targetFace(faces));
        LinearLayout tabs=row();
        tabs.setPadding(dp(10),0,dp(10),0);
        String[] names={"肤质","塑形"};
        for(int group=0;group<names.length;group++){
            int value=group;
            boolean active=faceGroup==value;
            TextView chip=label(names[group],13,active?ACCENT:TEXT,true);
            chip.setPadding(dp(13),0,dp(13),0);
            chip.setBackground(shape(active?FADED:0xff262a31,17,active?0xff437762:0));
            action(chip,names[group]+(active?"，已展开":"，展开"),()->{
                if(faceGroup==value)return;
                faceGroup=value;
                compact();panel();
            });
            tabs.addView(chip,lp(-2,32));
            gap(tabs,7);
        }
        tabs.addView(new View(this),weight(1));
        TextView natural=label("一键自然",13,ACCENT,true);
        action(natural,"调整磨皮、美白、红润和亮眼",()->{
            p.face[Recipe.SMOOTH]=38;
            p.face[Recipe.WHITEN]=24;
            p.face[Recipe.ROSY]=18;
            p.face[Recipe.BRIGHT]=25;
            panel();render(false);changed();
        });
        availability(natural,selected>=0);
        tabs.addView(natural,lp(78,40));
        resetPortrait=label("归零",13,TEXT,false);
        action(resetPortrait,"清除全部人像调整",()->{
            Arrays.fill(p.face,0);
            panel();render(false);changed();
        });
        availability(resetPortrait,p.faceEdited());
        tabs.addView(resetPortrait,lp(52,40));
        controls.addView(tabs,lp(-1,40));
        String status=source==null?message:faceError?"人脸检测失败，点此重试":
                detectingFaces?"正在检测人脸…":faces.isEmpty()?"未检测到人脸，已跳过人像调整":
                selected<0?"未找到原选人脸，点脸框重新选择":
                faces.size()==1?"已检测到 1 张脸":faceGroup==0?"肤质调整应用于全部 "+faces.size()+" 张脸":
                "当前第 "+(selected+1)+" / "+faces.size()+" 张脸 · 点脸框切换";
        TextView hint=label(status,12,faceError?ACCENT:SOFT,false);
        if(faceError)action(hint,status,()->{faceError=false;panel();});
        controls.addView(hint,lp(-1,24));
        ScrollView scroll=new ScrollView(this);
        LinearLayout sliders=col();
        scroll.addView(sliders);
        controls.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        int first=faceGroup==0?0:Recipe.SLIM,end=faceGroup==0?Recipe.SLIM:Recipe.FACE_COUNT;
        for(int k=first;k<end;k++)faceSlider(sliders,p,k,faceGroup==0?!faces.isEmpty():selected>=0);
    }
    private void faceSlider(LinearLayout sliders,Recipe p,int slot,boolean enabled){
        LinearLayout row=row();
        gap(row,14);
        TextView name=label(Recipe.FACE_NAMES[slot],13,TEXT,true);
        TextView value=label("",13,ACCENT,true);
        SeekBar slider=sliderBar();
        row.addView(name,lp(64,40));
        row.addView(slider,weight(40));
        row.addView(value,lp(51,40));
        gap(row,9);
        sliders.addView(row,lp(-1,40));
        availability(slider,enabled);
        slider.setMax(100);
        slider.setProgress(p.face[slot]);
        slider.setContentDescription(Recipe.FACE_NAMES[slot]);
        name.setTooltipText(Recipe.FACE_TIPS[slot]);
        value.setText(p.face[slot]+"%");
        action(value,"复位"+Recipe.FACE_NAMES[slot],()->{
            if(p.face[slot]==0)return;
            p.face[slot]=0;
            slider.setProgress(0);
            value.setText("0%");
            render(false);changed();
        });
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar s,int i,boolean user){
                if(!user||current()!=p)return;
                p.face[slot]=i;
                value.setText(i+"%");
                render(tracking);
                if(!tracking)changed();
            }
            @Override public void onStartTrackingTouch(SeekBar s){tracking=true;}
            @Override public void onStopTrackingTouch(SeekBar s){
                tracking=false;
                if(current()!=p)return;
                render(false);changed();
            }
        });
    }
    private void buildSlider(Recipe p,int k) {buildSlider(p,k,-1);}
    // mark: -1 regular control, 0 watermark opacity, 1 watermark size.
    private void buildSlider(Recipe p,int k,int mark) {
        LinearLayout row=row();
        gap(row,14);
        TextView sliderLabel=label("",13,TEXT,true);
        TextView sliderValue=label("",13,ACCENT,true);
        SeekBar slider=new SeekBar(this);
        slider.setProgressTintList(ColorStateList.valueOf(ACCENT));
        slider.setProgressBackgroundTintList(ColorStateList.valueOf(0xff3d434b));
        slider.setThumbTintList(ColorStateList.valueOf(ACCENT));
        slider.setSplitTrack(false);
        row.addView(sliderLabel,lp(k==Recipe.VIBRANCE?76:60,40));
        row.addView(slider,weight(mark>=0?40:46));
        row.addView(sliderValue,lp(51,40));
        gap(row,9);
        controls.addView(row,lp(-1,mark>=0?40:46));
        int low=0,high=100,val;
        String what;
        if(mark==0){what="透明度";val=p.opacity;}
        else if(mark==1){what="大小";low=5;high=80;val=p.size;}
        else if(filtering()) {what="强度";val=p.hasFilter()?p.strength:0;}
        else if(adjusting()){
            what=Recipe.ADJUST[k];
            high=k==Recipe.HUE?180:100;
            low=-high;
            val=p.tune[k];
        }
        else {what="拉直";low=-150;high=150;val=Math.round(p.angle*10);}
        sliderLabel.setText(what);
        slider.setMin(low);slider.setMax(high);slider.setProgress(val);
        slider.setContentDescription(what);
        if(adjusting()) sliderLabel.setTooltipText(Recipe.TIPS[k]);
        sliderValue.setText(valueLabel(k,val));
        slider.setEnabled((!filtering() || p.hasFilter()) && (mark<0 || (p.mark && !p.logo.isEmpty())));
        slider.setAlpha(slider.isEnabled()?1:.37f);
        action(sliderValue,"复位"+what,()->{
            if(!slider.isEnabled())return;
            int reset=mark==0?80:mark==1?24:filtering()?(p.lut.isEmpty()?75:100):0;
            slider.setProgress(reset);
            setParameter(p,k,reset,false,sliderValue,mark);
            changed();
        });
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar s,int i,boolean user) {
                if(!user||current()!=p)return;
                setParameter(p,k,i,tracking,sliderValue,mark);
                if(!tracking)changed();
            }
            @Override public void onStartTrackingTouch(SeekBar s){tracking=true;}
            @Override public void onStopTrackingTouch(SeekBar s){
                tracking=false;
                if(current()!=p)return;
                if(adjusting())rememberDraft();
                if(adjusting()||filtering())render(false);
                changed();
            }
        });
    }
    private String valueLabel(int k,int n) {
        if(tab==CROP)return String.format(Locale.ROOT,"%.1f°",n/10f);
        if(adjusting()){
            if(k==Recipe.EXPOSURE)return String.format(Locale.ROOT,"%+.2f",n/100f);
            return (n>0?"+":"")+n+(k==Recipe.HUE?"°":"");
        }
        return n+"%";
    }
    private void setParameter(Recipe p,int k,int n,boolean fast,TextView sliderValue,int mark) {
        if(filtering())p.strength=n;
        if(adjusting()){
            p.tune[k]=n;
            if(!fast)rememberDraft();
        }
        if(tab==CROP)p.angle=n*.1f;
        if(mark==0)p.opacity=n;
        if(mark==1)p.size=n;
        sliderValue.setText(valueLabel(k,n));
        if(adjusting()||filtering())render(fast);else preview.invalidate();
    }
}
