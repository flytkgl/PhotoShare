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
            ACCENT=0xff95efd0,FADED=0xff203933,LINE=0xff30343b,DIM=0xff4a5060;
    static final int LOGO=11,IMPORT_LUT=12;
    static final int PRESETS=0,COLOR=1,CROP=2,MARK=3,CURVE=4;
    private static final int FILTERS=5;
    static final int PORTRAIT=6;
    private static final int[] TOOL_IDS={PRESETS,COLOR,PORTRAIT,FILTERS,CROP,MARK};
    private static final int LIGHT=StyleSelection.LIGHT;
    private static final String[] TOOLS={"预设","调色","人像","滤镜","构图","水印"};

    final EditSession session=new EditSession();
    final EditHistory history=new EditHistory();
    final BatchEditController batch=new BatchEditController();
    PreviewRenderer renderer;
    ColorPanel colorPanel;
    PortraitPanel portraitPanel;
    WatermarkPanel watermarkPanel;
    FilterPanel filterPanel;
    PresetPanel presetPanel;

    boolean filtering(){return tab==FILTERS;}
    private boolean adjusting(){return colorPanel.adjusting();}
    private boolean explainedSwitch;
    private TextView notice;
    private LinearLayout sessionTools;
    LinearLayout batchTools;
    TextView positionLabel,reviewLabel,undoBatchButton,exposureButton;
    private View localUndo,localRedo;
    private List<Shot> reelShots(){return batch.reel(session.shots);}
    int curveChannel;
    private CurvePanel curvePanel;
    private FrameLayout stage;
    private LinearLayout header;
    FrameLayout overlay;
    private View rollToggle;
    private ImageView cover;
    boolean panelOpen;
    private View undoButton,redoButton,resetButton,caret;
    boolean reelOpen=true;
    private Curves savedCurves;
    private int returnTab;
    final Map<String,Bitmap> logos=new HashMap<>();
    Watermarks watermarks;
    final ExecutorService worker=Executors.newSingleThreadExecutor();
    final ExecutorService small=Executors.newSingleThreadExecutor();
    final Handler ui=new Handler(Looper.getMainLooper());
    Imaging imaging;
    int tab=COLOR;
    boolean busy,leaving;
    volatile int selection;
    float d;
    private LinearLayout root,nav;
    LinearLayout controls;
    private FrameLayout strip;
    private TextView counter;
    private HorizontalScrollView reel;
    Preview preview;
    private final Map<Integer, ImageView> tiles=new HashMap<>();
    private final Set<Shot> loaded=new HashSet<>();
    private int firstTile=-1,lastTile=-1;
    final Runnable polish=()->render(false);
    AlertDialog progress;
    private final ExecutorService saves=Executors.newSingleThreadExecutor();

    static Intent edit(Context owner,AlbumStore.Album album,Photo original){
        return new Intent(owner,Editor.class).putExtra("album",album.id())
                .putExtra("folder",EditStore.folder(album)).putExtra("photo",original.previewSource().ratingKey());
    }
    AlbumStore.Album album;
    private TextView done;

    private void openAlbum(Bundle saved){
        album=new AlbumStore(this).find(getIntent().getStringExtra("album"));
        if(album==null||!EditStore.folder(album).equals(getIntent().getStringExtra("folder"))){
            toast("相册已变更");finish();return;
        }
        worker.execute(()->{
            try {
                String focus=saved==null?getIntent().getStringExtra("photo"):saved.getString("focus");
                // Only the photo being edited is blocked by its own pending render; other uploads keep going.
                if(focus!=null && EditStore.get(this).pending(album,focus))
                    throw new java.io.IOException("这张照片正在生成成片，请稍后再修");
                Map<String,EditStore.Edit> edits=EditStore.get(this).read(album);
                List<Photo> originals=AlbumMedia.scan(getContentResolver(),album.folder());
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
                            // A photo with a render in flight is left out until it finishes.
                            if(stored.pending())continue;
                            try { shot.settings=Recipe.parse(stored.recipe()); }
                            catch(org.json.JSONException|RuntimeException bad){invalid++;continue;}
                        }
                        shot.initial=new Recipe(shot.settings);
                    }
                    shot.committed=new Recipe(shot.settings);
                    if(history.baseline()!=null && shot.identity.equals(focus))shot.committed.applyColorState(history.baseline());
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
                    session.shots.addAll(available);
                    session.excluded.addAll(omitted);
                    session.index=position;
                    workspace();
                    select(position);
                });
            }catch(Exception ex){
                String cause=ex instanceof java.io.IOException?ex.getMessage():null;
                ui.post(()->{if(!leaving){toast(cause!=null?cause:"无法打开编辑器，请检查相册或正在生成的任务");finish();}});
            }
        });
    }

    private void pickMore(){
        String[] names=new String[session.excluded.size()];
        for(int j=0;j<names.length;j++)names[j]=session.excluded.get(j).name;
        boolean[] checked=new boolean[names.length];
        new AlertDialog.Builder(this).setTitle("重新加入已移除的照片")
                .setMultiChoiceItems(names,checked,(dialog,k,on)->checked[k]=on)
                .setNegativeButton("取消",null)
                .setPositiveButton("加入本批",(dialog,k)->{
                    int first=session.shots.size();
                    for(int i=0;i<checked.length;i++)if(checked[i])session.shots.add(session.excluded.get(i));
                    if(first<session.shots.size()){
                        session.excluded.removeAll(session.shots.subList(first,session.shots.size()));
                        acceptDraft();
                        select(first);
                    }
                }).show();
    }
    private void updateDone(){
        int n=session.dirtyCount();
        if(done==null)return;
        done.setText(n>1?"完成·"+n:"完成");
        done.setContentDescription("完成并保存本次修改的 "+n+" 张照片");
    }
    private void discard(){
        if(busy)return;
        if(session.dirtyCount()==0){finish();return;}
        new AlertDialog.Builder(this).setTitle("放弃本次修改？")
                .setMessage("本次修改的 "+session.dirtyCount()+" 张照片将恢复到进入时的状态。")
                .setPositiveButton("放弃修改",(dialog,k)->finish())
                .setNegativeButton("继续编辑",null).show();
    }
    private void confirmEdits(){
        if(busy)return;
        if(session.empty()){toast("请等照片加载完成");return;}
        Map<String,String> changes=new LinkedHashMap<>();
        try {
            for(Shot shot:session.shots)if(shot.dirty()){
                if(shot.settings.mark&&!shot.settings.logo.isEmpty()&&!ExifWatermark.is(shot.settings.logo)&&logos.get(shot.settings.logo)==null){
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
                String cause=error instanceof IllegalStateException?error.getMessage():null;
                ui.post(()->{
                    if(leaving)return;
                    progress.dismiss();
                    busy=false;
                    toast(cause!=null?cause:"未保存，请检查空间或等待上一批处理完成");
                });
            }
        });
    }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        d=getResources().getDisplayMetrics().density;
        imaging=new Imaging(this);
        watermarks=new Watermarks(this);
        renderer=new PreviewRenderer(this);
        colorPanel=new ColorPanel(this);
        portraitPanel=new PortraitPanel(this);
        watermarkPanel=new WatermarkPanel(this);
        filterPanel=new FilterPanel(this);
        presetPanel=new PresetPanel(this);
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
            colorPanel.group=saved.getInt("toolGroup");
            colorPanel.normalReel=saved.getBoolean("normalReel",true);
            history.restoreBaseline(saved.getIntArray("baseline"));
            colorPanel.lastLight=saved.getInt("lastLight",Recipe.EXPOSURE);
            colorPanel.lastColor=saved.getInt("lastColor",Recipe.TEMPERATURE);
            colorPanel.lastHsl=saved.getInt("lastHsl",0);
            colorPanel.lastGrade=saved.getInt("lastGrade",0);
            colorPanel.toolScroll[colorPanel.group]=saved.getInt("toolScroll");
            if(!saved.containsKey("toolGroup") && tab==COLOR && saved.getInt("colorGroup")==1)tab=FILTERS;
            if(tab==CURVE && saved.containsKey("initialCurves"))
                savedCurves=new Curves(saved.getBundle("initialCurves"));
            curveChannel=saved.getInt("curveChannel");
            portraitPanel.faceGroup=saved.getInt("faceGroup",0);
            if(portraitPanel.faceGroup<0 || portraitPanel.faceGroup>=PortraitPanel.GROUPS.length)portraitPanel.faceGroup=0;
            colorPanel.adjust=saved.getInt("adjustment");
            colorPanel.band=saved.getInt("hslBand",0);
            colorPanel.wheel=saved.getInt("gradeWheel",0);
            if(saved.containsKey("adjustment")) {
                reelOpen=saved.getBoolean("reelOpen");
                panelOpen=saved.getBoolean("panelOpen",true);
            } else {
                if(tab>=2)tab--;
                colorPanel.adjust=saved.getInt("lightControl");
            }
        }
        openAlbum(saved);
    }
    @Override protected void onSaveInstanceState(Bundle out){
        super.onSaveInstanceState(out);
        if(session.empty())return;
        out.putString("focus",session.shots.get(session.index).identity);
        ArrayList<String> omitted=new ArrayList<>();
        for(Shot shot:session.excluded)omitted.add(shot.identity);
        out.putStringArrayList("excluded",omitted);
        out.putInt("tab",tab);
        out.putInt("toolGroup",colorPanel.group);
        out.putBoolean("normalReel",colorPanel.normalReel);
        out.putIntArray("baseline",history.baseline());
        out.putInt("lastLight",colorPanel.lastLight);
        out.putInt("lastColor",colorPanel.lastColor);
        out.putInt("lastHsl",colorPanel.lastHsl);
        out.putInt("lastGrade",colorPanel.lastGrade);
        out.putInt("hslBand",colorPanel.band);
        out.putInt("gradeWheel",colorPanel.wheel);
        out.putInt("toolScroll",colorPanel.toolBarScroll());
        if(savedCurves!=null) {
            Bundle first=new Bundle();
            savedCurves.save(first);
            out.putBundle("initialCurves",first);
        }
        out.putInt("curveChannel",curveChannel);
        out.putInt("faceGroup",portraitPanel.faceGroup);
        out.putInt("adjustment",colorPanel.adjust);
        out.putBoolean("reelOpen",reelOpen);
        out.putBoolean("panelOpen",panelOpen);
        // Re-scan the unchanged photos instead of putting the whole album in the activity bundle.
        int count=0;
        for(Shot shot:session.shots){
            if(shot!=session.shots.get(session.index) && !shot.dirty())continue;
            Bundle entry=shot.settings.save();
            entry.putString("source",shot.identity);
            entry.putBundle("before",shot.initial.save());
            out.putBundle("shot"+count++,entry);
        }
        out.putInt("count",count);
    }
    @Override protected void onDestroy() {
        leaving=true;
        batch.dismissPicker();
        renderer.cancel();
        selection++;
        renderer.release();
        ui.removeCallbacksAndMessages(null);
        small.shutdownNow();
        worker.shutdownNow();
        saves.shutdown();
        if(progress!=null)progress.dismiss();
        super.onDestroy();
    }
    @Override public void onBackPressed(){
        if(adjusting())colorPanel.finishTool(false);
        else if(tab==CURVE)closeCurves(false);
        else discard();
    }
    Recipe current(){return session.current();}
    int dp(float x){return Math.round(d*x);}
    LinearLayout col(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    LinearLayout.LayoutParams lp(int w,int h){return new LinearLayout.LayoutParams(w<0?w:dp(w),h<0?h:dp(h));}
    LinearLayout.LayoutParams weight(int h){return new LinearLayout.LayoutParams(0,h<0?h:dp(h),1);}
    void gap(LinearLayout v,int x){v.addView(new View(this),lp(x,1));}
    void space(LinearLayout v,int h){v.addView(new View(this),lp(1,h));}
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
    void action(View v,String desc,Runnable run) {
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
    void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
    void pick(int kind) {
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
        if(kind==IMPORT_LUT)filterPanel.importLut(uris.iterator().next());
        else if(kind==LOGO && current()!=null)watermarkPanel.importImage(uris.iterator().next());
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
                if(session.currentShot()==shot){cover.setImageBitmap(result);renderer.filterTiles(shot);}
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
            action(cancel,"取消当前照片的本次调整",()->colorPanel.finishTool(false));
            nav.addView(cancel,lp(60,-1));
            nav.addView(label(colorPanel.groupName(),15,TEXT,true),weight(-1));
            TextView accept=label("✓",23,ACCENT,true);
            action(accept,"确认当前照片的调整",()->colorPanel.finishTool(true));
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
    void compact(){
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
                tab==MARK?(shortScreen?148:158):tab==PORTRAIT?portraitPanel.panelHeight(shortScreen):
                tab!=COLOR?104:!adjusting()?76:colorPanel.panelHeight());
        if(controls.getLayoutParams().height!=panelHeight){
            controls.getLayoutParams().height=panelHeight;
            controls.requestLayout();
        }
    }
    HorizontalScrollView scroll(){
        HorizontalScrollView v=new HorizontalScrollView(this);
        v.setHorizontalScrollBarEnabled(false);
        v.setOverScrollMode(View.OVER_SCROLL_NEVER);
        return v;
    }
    private int reelStart(){return dp(batch.reviewing()||session.excluded.isEmpty()?6:57);}
    void centerReel(){
        if(!reelOpen){bindVisibleTiles();return;}
        reel.post(()->{
            if(leaving||session.empty())return;
            int pos=batch.reviewing()?batch.reel(session.shots).indexOf(session.currentShot()):session.index;
            int center=reelStart()+pos*dp(52)+dp(23);
            reel.scrollTo(Math.max(0,center-reel.getWidth()/2),0);
            bindVisibleTiles();
        });
    }
    void thumbnails(){
        strip.setMinimumWidth(reelStart()+reelShots().size()*dp(52)+dp(1));
        firstTile=lastTile=-1;
        tiles.clear();
        strip.removeAllViews();
        if(!batch.reviewing()&&!session.excluded.isEmpty()){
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
        if(session.empty() || leaving)return;
        List<Shot> visibleShots=reelShots();
        int first=reelOpen?Math.min(visibleShots.size(),Math.max(0,reel.getScrollX()/dp(52)-3)):0;
        int end=reelOpen?Math.min(visibleShots.size(),(reel.getScrollX()+reel.getWidth())/dp(52)+3):0;
        if(firstTile==first && lastTile==end)return;
        firstTile=first;
        lastTile=end;
        Shot selected=session.currentShot();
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
        box.setBackground(shape(BG,10,session.currentShot()==shot?ACCENT:0));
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
        int target=batch.reviewing()?session.shots.indexOf(shot):pos;
        action(box,"第 "+(target+1)+" 张，"+shot.name,()->{
            if(session.index!=target) {
                if(acceptDraft()&&!explainedSwitch){
                    showNotice("已保留第 "+(session.index+1)+" 张调整");
                    explainedSwitch=true;
                }
                select(target);
            } else if(renderer.source==null){
                acceptDraft();
                select(target);
            }
        });
        if(!batch.reviewing())box.setOnLongClickListener(v->{remove(target);return true;});
        FrameLayout.LayoutParams size=new FrameLayout.LayoutParams(dp(47),dp(47),Gravity.CENTER_VERTICAL);
        size.leftMargin=reelStart()+pos*dp(52);
        strip.addView(box,size);
        tiles.put(pos,tile);
    }
    private void remove(int pos){
        new AlertDialog.Builder(this).setTitle("移除照片并放弃它的本次修改？")
            .setNegativeButton("取消",null).setPositiveButton("移除",(a,b)->{
                acceptDraft();
                Shot removed=session.shots.remove(pos);
                batch.removed(removed);
                removed.settings=new Recipe(removed.initial);
                removed.committed=new Recipe(removed.initial);
                removed.past.clear();
                removed.future.clear();
                session.excluded.add(removed);
                if(session.empty()){
                    selection++;renderer.cancel();
                    renderer.resetForSelection();
                    finish();
                } else select(Math.min(session.shots.size()-1,session.index-(pos<session.index?1:0)));
            }).show();
    }
    void select(int pos) {
        if(adjusting() && colorPanel.toolBar!=null)colorPanel.toolScroll[colorPanel.group]=colorPanel.toolBar.getScrollX();
        session.index=pos;
        if(adjusting()){
            beginDraft();
            if(history.dirty(current()))rememberDraft();
        }
        watermarkPanel.restoreLogo(current());
        int id=++selection;
        renderer.cancel();
        renderer.resetForSelection();
        portraitPanel.resetForSelection();
        preview.resetZoom();
        overlay.setVisibility(tab==CURVE?View.GONE:View.VISIBLE);
        updateDone();
        counter.setText((pos+1)+" / "+session.shots.size());
        updateBatchBar();
        navigation();
        updateHistory();
        thumbnails();
        centerReel();
        if(session.shots.get(pos).thumb!=null)renderer.filterTiles(session.shots.get(pos));
        if(!filtering() || renderer.looks().isEmpty())panel();
        Shot shot=session.shots.get(pos);
        int span=Math.max(preview.getWidth(),preview.getHeight());
        if(span<=0)span=Math.max(root.getWidth(),root.getHeight());
        int target=Math.max(1200,Math.min(1600,span));
        renderer.load(shot,target,id);
    }
    void detail(float z){renderer.detail(z);}
    private void render(boolean fast){renderer.render(fast);}
    void switchTab(int value) {
        if(value==CURVE && tab!=CURVE) {
            if(renderer.source==null){toast("请等照片加载完成");return;}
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
    void updateHistory(){
        if(session.empty() || undoButton==null)return;
        Shot shot=session.currentShot();
        availability(localUndo,history.hasDrafts() || !shot.past.isEmpty());
        availability(localRedo,history.hasRedrafts() || (!history.hasDrafts() && !shot.future.isEmpty()));
        availability(undoButton,!shot.past.isEmpty());
        availability(redoButton,!shot.future.isEmpty());
        availability(resetButton,shot.settings.edited());
    }
    void availability(View button,boolean available){
        button.setEnabled(available);
        button.setAlpha(available?1f:.3f);
    }
    private void restoreStep(boolean forward){
        if(busy||current()==null)return;
        Shot shot=session.currentShot();
        if(adjusting()){
            if(history.step(current(),forward)){
                panel();render(false);changed();
                return;
            }
            if(history.blocked(forward))return;
        }
        if(!EditHistory.canStep(shot,forward))return;
        EditHistory.step(shot,forward);
        if(adjusting()){
            history.offset(forward?1:-1);
            history.clearRedrafts();
            history.rebase(current());
        }
        watermarkPanel.restoreLogo(current());
        preview.resetZoom();
        panel();
        render(false);
        changed();
    }
    void changed(){
        if(current()==null)return;
        if(adjusting()){
            updateHistory();
            colorPanel.updateToolDots();
            thumbnails();
            return;
        }
        EditHistory.commit(session.currentShot());
        if(tab==PORTRAIT&&panelOpen)portraitPanel.refreshAvailability(current());
        updateDone();
        updateHistory();
        navigation();
        logos.keySet().removeIf(key->session.shots.stream().noneMatch(s->s.usesLogo(key)));
        preview.invalidate();
        thumbnails();
    }
    private void reset(){
        if(current()==null)return;
        new AlertDialog.Builder(this).setTitle("重置当前照片的全部调整？")
            .setPositiveButton("重置",(a,b)->{
                session.currentShot().settings=new Recipe();
                preview.resetZoom();
                panel();render(false);changed();
            }).setNegativeButton("取消",null).show();
    }
    void showNotice(String text){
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
    private void applyBatch(){batch.chooseTargets(this);}
    void bindBatchImage(Shot shot,ImageView view){bindBatchImage(shot,view,270);}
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
    void updateBatchBar(){batch.updateBar(this);}
    private void toggleReview(){batch.toggleReview(this);}
    private void reviewExposure(){batch.reviewExposure(this);}
    private void undoBatch(){batch.undo(this);}
    TextView chip(LinearLayout row,String name,boolean active,Runnable onClick) {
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
    void refreshHistogram(){
        if(curvePanel==null || renderer.base()==null)return;
        CurvePanel panel=curvePanel;
        Recipe settings=new Recipe(current());
        settings.curves=new Curves();
        Bitmap photo=renderer.base();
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
        return p.hasTone();
    }
    void beginDraft(){
        history.begin(current());
    }
    void rememberDraft(){
        history.remember(current());
    }
    boolean acceptDraft(){
        if(!adjusting()||!history.hasBaseline())return false;
        boolean edited=history.dirty(current());
        EditHistory.commit(session.currentShot());
        history.reset();
        return edited;
    }
    void panel(){
        renderer.tileGeneration++;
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
            presetPanel.presetStrip();
            return;
        }
        if(tab==PORTRAIT){
            portraitPanel.portraitPanel(p);
            return;
        }
        boolean filters=filtering();
        int controlH=controls.getLayoutParams().height;
        if(adjusting()){colorPanel.tuningPanel(p);return;}
        colorPanel.toolBar=null;
        if(tab==COLOR){colorPanel.colorGroups(p);return;}
        int lineH=controlH-dp(tab==MARK?84:53);
        controls.addView(bar,new LinearLayout.LayoutParams(-1,lineH));
        if(filters) {
            filterPanel.filterStrip(line,bar,p,lineH);
        } else if(tab==CROP) {
            chip(line,"↻ 旋转",false,()->{
                if(renderer.source==null)return;
                p.turns=(p.turns+1)%4;
                p.fit(renderer.source.getWidth(),renderer.source.getHeight());
                preview.resetZoom();changed();
            });
            for(int i=0;i<Recipe.RATIOS.length;i++){
                int k=i;
                TextView v=chip(line,Recipe.RATIOS[i],p.ratio==i,()->{
                    if(renderer.source==null)return;
                    p.ratio=k;
                    p.fit(renderer.source.getWidth(),renderer.source.getHeight());
                    preview.resetZoom();panel();changed();
                });
                if(i==p.ratio && i>1)center(bar,v);
            }
            chip(line,"恢复构图",false,()->{
                p.turns=p.ratio=0;p.angle=0;p.crop.set(0,0,1,1);
                preview.resetZoom();panel();changed();
            });
        } else {
            watermarkPanel.markStrip(line,bar,p,lineH);
        }
        if(tab==MARK){
            buildSlider(p,-1,0);
            buildSlider(p,-1,1);
        } else buildSlider(p,-1);
    }
    void center(HorizontalScrollView bar,View item){
        bar.post(()->bar.scrollTo(Math.max(0,item.getLeft()+item.getWidth()/2-bar.getWidth()/2),0));
    }
    String watermarkName(Recipe p){return watermarkPanel.watermarkName(p);}

    // EXIF capture-parameter text lines, cached per photo and field selection. Returns null
    // while the background read is in flight; the preview redraws once they are ready.
    private final Map<String,String[]> exifCache=new HashMap<>();
    private final Set<String> exifPending=new HashSet<>();
    String[] exifLines(Recipe p){
        if(!ExifWatermark.is(p.logo))return null;
        Shot shot=session.currentShot();
        if(shot==null || shot.uri==null)return null;
        String key=shot.uri+"#"+p.exif;
        String[] lines=exifCache.get(key);
        if(lines!=null)return lines;
        Uri uri=shot.uri;
        if(exifPending.add(key)){
            int fields=p.exif;
            small.execute(()->{
                String[] result=ExifWatermark.lines(this,uri,fields);
                ui.post(()->{
                    exifPending.remove(key);
                    exifCache.put(key,result);
                    if(!leaving)preview.invalidate();
                });
            });
        }
        return null;
    }

    String filterName(Recipe p){return filterPanel.filterName(p);}
    void markMoved(){watermarkPanel.markMoved();}
    void ensureFaces(){portraitPanel.ensureFaces();}
    boolean facesPickable(){return portraitPanel.facesPickable();}
    List<Faces.Face> faceList(){return portraitPanel.faceList();}
    void selectFace(int choice){portraitPanel.selectFace(choice);}
    void buildSlider(Recipe p,int k) {buildSlider(p,k,-1);}
    // mark: -1 regular control, 0 watermark opacity, 1 watermark size.
    void buildSlider(Recipe p,int k,int mark) {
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
        row.addView(sliderValue,lp(47,40));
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
        int neutral=mark==0?80:mark==1?24:filtering()?(!p.lut.isEmpty()||p.look==6?100:75):0;
        sliderLabel.setText(what);
        slider.setMin(low);slider.setMax(high);slider.setProgress(val);
        slider.setContentDescription(what);
        if(adjusting()) sliderLabel.setTooltipText(Recipe.TIPS[k]);
        sliderValue.setText(valueLabel(k,val));
        final boolean enabled=(!filtering() || p.hasFilter()) && (mark<0 || (p.mark && !p.logo.isEmpty()));
        slider.setEnabled(enabled);
        slider.setAlpha(enabled?1:.37f);
        Glyph reset=new Glyph(this,5,DIM);
        reset.setPadding(dp(6),dp(6),dp(6),dp(6));
        reset.setEnabled(enabled);
        gap(row,3);
        row.addView(reset,lp(30,30));
        gap(row,6);
        Runnable syncReset=()->{
            boolean active=enabled && slider.getProgress()!=neutral;
            reset.tint(active?ACCENT:DIM);
            sliderValue.setTextColor(active?ACCENT:SOFT);
        };
        action(reset,"复位"+what,()->{
            if(!enabled || slider.getProgress()==neutral)return;
            slider.setProgress(neutral);
            setParameter(p,k,neutral,false,sliderValue,mark);
            syncReset.run();
            changed();
        });
        syncReset.run();
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar s,int i,boolean user) {
                if(!user||current()!=p)return;
                setParameter(p,k,i,tracking,sliderValue,mark);
                syncReset.run();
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
