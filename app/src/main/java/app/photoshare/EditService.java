package app.photoshare;

import android.app.*;
import android.content.*;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.*;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;

/** Serial processing bounds peak bitmap use. The queue survives activity and service recreation. */
public final class EditService extends Service {
    private static final String CHANNEL="photo_render";
    private static final int ID=431;
    private final ExecutorService worker=Executors.newSingleThreadExecutor();
    private final Handler main=new Handler(Looper.getMainLooper());
    private volatile boolean stopped;
    private boolean running;
    private int lastStart;
    private EditStore store;
    private WakeLockHolder lock;

    static void start(Context app){
        app.startForegroundService(new Intent(app,EditService.class));
    }
    @Override public IBinder onBind(Intent intent){return null;}
    @Override public void onCreate(){
        super.onCreate();
        store=EditStore.get(this);
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL,"生成成片",NotificationManager.IMPORTANCE_LOW));
        lock=new WakeLockHolder(this);
    }
    private Notification notice(String text){
        return new Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_share_notification)
                .setContentTitle("正在生成成片").setContentText(text).setOnlyAlertOnce(true)
                .setContentIntent(PendingIntent.getActivity(this,ID,new Intent(this,MainActivity.class),
                        PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT))
                .setOngoing(true).build();
    }
    @Override public int onStartCommand(Intent intent,int flags,int id){
        lastStart=id;
        startForeground(ID,notice("正在读取已确认的调整"));
        if(!running)drain();
        return START_STICKY;
    }
    private void drain(){
        running=true;
        int start=lastStart;
        worker.execute(()->{
            try {
                lock.acquire();
                EditStore.Job job;
                AlbumStore albums=new AlbumStore(this);
                while(!stopped && (job=store.next())!=null){
                    AlbumStore.Album album=albums.find(job.album());
                    if(album==null || !job.folder().equals(EditStore.folder(album))){
                        store.complete(job,null,"相册或文件夹已更改");
                        continue;
                    }
                    generate(album);
                }
            } finally {
                lock.release();
                main.post(()->{
                    if(stopped)return;
                    running=false;
                    if(start!=lastStart)drain();
                    else stopSelfResult(start);
                });
            }
        });
    }

    private void generate(AlbumStore.Album album){
        ContentResolver resolver=getContentResolver();
        LinkedHashMap<String,EditStore.Edit> batch=new LinkedHashMap<>();
        store.read(album).forEach((key,item)->{if(item.pending())batch.put(key,item);});
        Map<String,Photo> originals=new HashMap<>();
        Map<EditStore.Job,Uri> complete=new LinkedHashMap<>();
        Map<EditStore.Job,String> failed=new LinkedHashMap<>();
        int scaled=0;
        try{
            for(Photo p:AlbumMedia.scan(resolver,album.folder()))originals.put(p.ratingKey(),p);
            if(!AlbumMedia.hasWriteGrant(resolver,album.folder()))throw new IOException("请重新授权相册写入权限");
            store.cleanupInterrupted(resolver,album);
            Uri out=EditStore.outputFolder(resolver,album.folder(),true);
            Imaging imaging=new Imaging(this);
            Watermarks watermarks=new Watermarks(this);
            int position=0;
            for(Map.Entry<String,EditStore.Edit> entry:batch.entrySet()){
                if(stopped)return;
                EditStore.Job item=new EditStore.Job(album.id(),EditStore.folder(album),entry.getKey(),entry.getValue().recipe());
                Photo src=originals.get(item.source());
                String count=(++position)+" / "+batch.size();
                if(position==1 || position%3==0 || position==batch.size()){
                    getSystemService(NotificationManager.class).notify(ID,notice(album.name()+"  ·  "+count));
                    update(album.id(),count);
                }
                Bitmap logo=null;
                Uri temporary=null;
                try {
                    if(src==null)throw new IOException("找不到原片或文件已变更");
                    Recipe settings=Recipe.parse(item.recipe());
                    if(settings.mark && !settings.logo.isEmpty() && !ExifWatermark.is(settings.logo))
                        logo=watermarks.load(settings.logo);
                    String stem=src.name().replaceFirst("\\.[^.]+$","");
                    if(stem.length()>52)stem=stem.substring(0,52);
                    String name=stem+"_成片_"+UUID.randomUUID().toString().substring(0,12)+".jpg";
                    temporary=DocumentsContract.createDocument(resolver,AlbumMedia.directory(out),"image/jpeg",name);
                    if(temporary==null)throw new IOException("无法创建成片");
                    if(imaging.export(AlbumMedia.photoDocument(album.folder(),src),settings,logo,temporary))scaled++;
                    if(!valid(resolver,temporary))throw new IOException("成片文件不完整");
                    complete.put(item,temporary);
                    temporary=null;
                } catch(Exception|OutOfMemoryError error){
                    String cause=error instanceof IOException?error.getMessage():null;
                    failed.put(item,cause!=null?cause:"请检查照片、图片水印和剩余空间");
                } finally {
                    if(logo!=null)logo.recycle();
                    if(temporary!=null)try{DocumentsContract.deleteDocument(resolver,temporary);}
                    catch(IOException|RuntimeException ignored){}
                }
            }
            AlbumStore.Album latest=new AlbumStore(this).find(album.id());
            if(latest==null || !EditStore.folder(latest).equals(EditStore.folder(album)))throw new IOException("相册已改变");
            // One transaction publishes all successful outputs. Failed items retain the last good version.
            android.database.sqlite.SQLiteDatabase db=store.getWritableDatabase();
            db.beginTransaction();
            try {
                complete.forEach((job,uri)->store.complete(job,uri,null));
                failed.forEach((job,error)->store.complete(job,null,error));
                db.setTransactionSuccessful();
            }finally{db.endTransaction();}
        }catch(Exception|OutOfMemoryError e){
            // Do not mark newer uploads that arrived after this batch was read as failed.
            for(Map.Entry<String,EditStore.Edit> entry:batch.entrySet()){
                EditStore.Job job=new EditStore.Job(album.id(),EditStore.folder(album),entry.getKey(),entry.getValue().recipe());
                store.complete(job,null,"生成失败，请检查文件夹授权或存储空间");
            }
        }finally{
            update(album.id(),null);
            AlbumSignals.folderChanged(album.folder());
            if(scaled>0){
                String info=scaled+" 张成片受内存限制，已缩小尺寸";
                main.post(()->android.widget.Toast.makeText(this,info,android.widget.Toast.LENGTH_LONG).show());
            }
        }
    }
    private static boolean valid(ContentResolver resolver,Uri uri)throws IOException {
        android.graphics.BitmapFactory.Options options=new android.graphics.BitmapFactory.Options();
        options.inJustDecodeBounds=true;
        try(java.io.InputStream stream=resolver.openInputStream(uri)){
            if(stream==null)return false;
            android.graphics.BitmapFactory.decodeStream(stream,null,options);
            return options.outWidth>0 && options.outHeight>0;
        }
    }
    private static final Map<String,String> status=new java.util.concurrent.ConcurrentHashMap<>();
    static String progress(String album){return status.get(album);}
    private static void update(String id,String line){
        if(line==null)status.remove(id);else status.put(id,line);
        // Clearing the progress is always followed by a folder change signal; emit only once.
        if(line!=null)AlbumSignals.editing(id);
    }
    @Override public void onTimeout(int id,int type){stopSelf();}
    @Override public void onDestroy(){
        stopped=true;
        worker.shutdownNow();
        lock.release();
        super.onDestroy();
    }
    private static final class WakeLockHolder {
        private final PowerManager.WakeLock wake;
        WakeLockHolder(Context context){
            wake=context.getSystemService(PowerManager.class)
                    .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"PhotoShare:Edit");
            wake.setReferenceCounted(false);
        }
        synchronized void acquire(){wake.acquire(45*60*1000L);}
        synchronized void release(){if(wake.isHeld())wake.release();}
    }
}
