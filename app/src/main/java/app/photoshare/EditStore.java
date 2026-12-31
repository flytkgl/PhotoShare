package app.photoshare;

import android.content.*;
import android.database.Cursor;
import android.database.sqlite.*;
import android.net.Uri;
import android.provider.DocumentsContract;
import java.io.*;
import java.util.*;
import static android.provider.DocumentsContract.Document.*;

/** The published pointer and the latest confirmed recipe are independent. Only a completed
 * render can advance the pointer, and a withdrawn pointer remains available locally. */
final class EditStore extends SQLiteOpenHelper {
    private static EditStore instance;
    static synchronized EditStore get(Context context) {
        if(instance==null)instance=new EditStore(context.getApplicationContext());
        return instance;
    }
    private EditStore(Context app){super(app,"edits.db",null,1);}
    @Override public void onCreate(SQLiteDatabase db){
        db.execSQL("CREATE TABLE edits(album TEXT, folder TEXT, source TEXT, recipe TEXT NOT NULL, " +
                "output TEXT, visible INTEGER DEFAULT 0, state TEXT, error TEXT, " +
                "PRIMARY KEY(album,folder,source))");
    }
    @Override public void onUpgrade(SQLiteDatabase db,int from,int to){throw new IllegalStateException();}
    static final String SUBDIR="修图成片";
    static final String WHERE="album=? AND folder=? AND source=?";
    static String folder(AlbumStore.Album album) {
        return AlbumMedia.folderIdentity(album.folder()).toString();
    }
    record Edit(String recipe, String output, boolean visible, String state,String error) {
        boolean pending(){return "pending".equals(state);}
        boolean failed(){return "error".equals(state);}
        String badge(){
            if(pending())return "生成中";
            if(failed())return "生成失败";
            return visible?"已修":"已撤回";
        }
    }
    record AlbumEdits(Map<String,Edit> edits, Map<String,Photo> images) {
        Edit edit(Photo source){return edits.get(source.sourceId());}
        Photo image(Photo source){return images.get(source.sourceId());}
    }
    static final AlbumEdits EMPTY=new AlbumEdits(Collections.emptyMap(),Collections.emptyMap());

    Map<String,Edit> read(AlbumStore.Album album){
        Map<String,Edit> rows=new HashMap<>();
        try(Cursor c=getReadableDatabase().rawQuery(
                "SELECT source,recipe,output,visible,state,error FROM edits WHERE album=? AND folder=?",
                new String[]{album.id(),folder(album)})){
            while(c.moveToNext())rows.put(c.getString(0),new Edit(c.getString(1),c.getString(2),
                    c.getInt(3)==1,c.getString(4),c.getString(5)));
        }
        return rows;
    }
    private long count(String id){
        return android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT count(*) FROM edits WHERE state='pending'"+(id==null?"":" AND album=?"),
                id==null?null:new String[]{id});
    }
    boolean pending(String id){return count(id)>0;}
    /** Task conflicts are tracked per photo so another upload or batch cannot block this one. */
    boolean pending(AlbumStore.Album album,String source){
        return android.database.DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT count(*) FROM edits WHERE state='pending' AND album=? AND folder=? AND source=?",
                new String[]{album.id(),folder(album),source})>0;
    }

    void enqueue(AlbumStore.Album album,Map<String,String> changed) {
        SQLiteDatabase db=getWritableDatabase();
        db.beginTransaction();
        try {
            for(String source:changed.keySet()){
                if(pending(album,source))throw new IllegalStateException("这张照片正在生成成片，请稍后再保存");
            }
            for(Map.Entry<String,String> entry:changed.entrySet()){
                db.execSQL("INSERT OR IGNORE INTO edits(album,folder,source,recipe) VALUES(?,?,?,?)",
                        new Object[]{album.id(),folder(album),entry.getKey(),entry.getValue()});
                db.execSQL("UPDATE edits SET recipe=?,state='pending',error=NULL WHERE "+WHERE,
                        new Object[]{entry.getValue(),album.id(),folder(album),entry.getKey()});
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    // Several cameras can finish uploads while an earlier manual or automatic batch renders.
    // Only claim a new source. An existing manual edit always wins.
    boolean enqueueUpload(AlbumStore.Album album,String source,String recipe){
        ContentValues row=new ContentValues();
        row.put("album",album.id());
        row.put("folder",folder(album));
        row.put("source",source);
        row.put("recipe",recipe);
        row.put("state","pending");
        return getWritableDatabase().insertWithOnConflict("edits",null,row,SQLiteDatabase.CONFLICT_IGNORE)!=-1;
    }
    record Job(String album,String folder,String source,String recipe) {}
    Job next(){
        try(Cursor c=getReadableDatabase().rawQuery("SELECT album,folder,source,recipe FROM edits "+
                "WHERE state='pending' ORDER BY rowid LIMIT 1",null)){
            return c.moveToFirst()?new Job(c.getString(0),c.getString(1),c.getString(2),c.getString(3)):null;
        }
    }
    void complete(Job job,Uri output,String error) {
        ContentValues v=new ContentValues();
        v.put("error",error);
        v.put("state",error==null?"ready":"error");
        if(output!=null){v.put("visible",1);v.put("output",output.toString());}
        getWritableDatabase().update("edits",v,WHERE+" AND state='pending'",
                new String[]{job.album,job.folder,job.source});
    }
    boolean setPublished(AlbumStore.Album album, Photo source, Edit expected, boolean publish) {
        ContentValues values = new ContentValues();
        values.put("visible", publish);
        return getWritableDatabase().update("edits", values,
                WHERE + " AND output=? AND visible=? AND state!='pending'",
                new String[]{album.id(), folder(album), source.sourceId(), expected.output(), publish ? "0" : "1"}) == 1;
    }

    boolean deleteOutput(ContentResolver resolver, AlbumStore.Album album, Photo source, Photo output) throws IOException {
        Edit edit = read(album).get(source.sourceId());
        String uri = AlbumMedia.photoDocument(album.folder(), output).toString();
        if (!output.finished() || edit == null || edit.pending() || !uri.equals(edit.output())) return false;
        if (!AlbumMedia.delete(resolver, album.folder(), output)) return false;
        // Keep the recipe for further adjustments, but retire only the file we just removed.
        ContentValues values = new ContentValues();
        values.putNull("output");
        values.put("visible", 0);
        getWritableDatabase().update("edits", values, WHERE + " AND output=?",
                new String[]{album.id(), folder(album), source.sourceId(), uri});
        return true;
    }

    // A client can request a cached ID while the share service is still rescanning the album.
    private Photo.Opener publishedFile(ContentResolver resolver, AlbumStore.Album album, Photo source, Uri file) {
        String[] args = {album.id(), folder(album), source.sourceId(), file.toString()};
        return new Photo.Opener() {
            @Override public boolean published() {
                try (Cursor row = getReadableDatabase().query("edits", new String[]{"1"},
                        WHERE + " AND output=? AND visible=1", args, null, null, null)) {
                    return row.moveToFirst();
                } catch (SQLiteException unavailable) {
                    return false;
                }
            }
            @Override public InputStream open() throws IOException {
                if (!published()) throw new FileNotFoundException("成片已撤回或更新");
                InputStream stream = resolver.openInputStream(file);
                if (stream == null) throw new FileNotFoundException();
                return stream;
            }
        };
    }

    void retry(AlbumStore.Album album){
        getWritableDatabase().execSQL("UPDATE edits SET state='pending',error=NULL "+
                "WHERE album=? AND folder=? AND state='error'",new Object[]{album.id(),folder(album)});
    }
    void forget(String id){getWritableDatabase().delete("edits","album=?",new String[]{id});}

    // Only look up documents created by this app. A file placed in the output folder by
    // another program, or a file from a failed batch, must never appear in the share.
    AlbumEdits snapshot(ContentResolver resolver, AlbumStore.Album album,List<Photo> originals) {
        return snapshot(resolver, album, originals, false);
    }

    private AlbumEdits snapshot(ContentResolver resolver, AlbumStore.Album album, List<Photo> originals,
                                boolean forDownload) {
        Map<String,Edit> edits=read(album);
        if(edits.isEmpty())return EMPTY;
        Map<String,Photo> results=new HashMap<>();
        try {
            Uri out=outputFolder(resolver,album.folder(),false);
            if(out!=null){
                Map<String,Photo> wanted=new HashMap<>();
                for(Photo photo:originals){
                    if(photo.pairedRaw())continue;
                    Edit e=edits.get(photo.sourceId());
                    if(e!=null && e.output!=null)wanted.put(e.output,photo);
                }
                try(Cursor rows=resolver.query(AlbumMedia.children(out),new String[]{COLUMN_DOCUMENT_ID,
                        COLUMN_DISPLAY_NAME,COLUMN_LAST_MODIFIED,COLUMN_SIZE},null,null,null)){
                    while(rows!=null && rows.moveToNext()){
                        Uri file=DocumentsContract.buildDocumentUriUsingTree(out,rows.getString(0));
                        Photo master=wanted.get(file.toString());
                        if(master==null || rows.getLong(3)<=0)continue;
                        String key=DocumentsContract.buildDocumentUri(file.getAuthority(),rows.getString(0)).toString();
                        // Local deletion verifies the actual filename. Web downloads use the original stem.
                        String name=forDownload ? master.name().replaceFirst("\\.[^.]+$","")+".jpg" : rows.getString(1);
                        if(name==null)continue;
                        results.put(master.sourceId(),new Photo(key,name,rows.getLong(2),rows.getLong(3),
                                publishedFile(resolver,album,master,file),
                                edge->AlbumMedia.render(resolver,file,edge),PhotoNames.Format.JPG,null,master.key()));
                    }
                }
            }
        } catch(IOException|RuntimeException unavailable){
            // Keep original sharing available even if the separate directory becomes inaccessible.
        }
        return new AlbumEdits(edits,results);
    }

    /** Deletes leftover render outputs from interrupted batches that no edit row points to. */
    int cleanupInterrupted(ContentResolver resolver,AlbumStore.Album album) {
        Set<String> referenced=new HashSet<>();
        try(Cursor rows=getReadableDatabase().rawQuery(
                "SELECT output FROM edits WHERE album=? AND folder=? AND output IS NOT NULL",
                new String[]{album.id(),folder(album)})){
            while(rows.moveToNext()){
                String output=rows.getString(0);
                if(output==null)continue;
                try{referenced.add(DocumentsContract.getDocumentId(Uri.parse(output)));}
                catch(RuntimeException ignored){}
            }
        }
        int removed=0;
        try{
            Uri out=outputFolder(resolver,album.folder(),false);
            if(out==null)return 0;
            List<String> stale=new ArrayList<>();
            try(Cursor rows=resolver.query(AlbumMedia.children(out),
                    new String[]{COLUMN_DOCUMENT_ID,COLUMN_DISPLAY_NAME},null,null,null)){
                while(rows!=null && rows.moveToNext()){
                    String id=rows.getString(0),name=rows.getString(1);
                    if(name==null || !name.matches(".*_成片_[0-9a-f]{8}-[0-9a-f]{3}\\.jpg"))continue;
                    if(!referenced.contains(id))stale.add(id);
                }
            }
            for(String id:stale){
                Uri file=DocumentsContract.buildDocumentUriUsingTree(out,id);
                try{if(DocumentsContract.deleteDocument(resolver,file))removed++;}
                catch(IOException|RuntimeException ignored){}
            }
        }catch(IOException|RuntimeException unavailable){
            // Best effort: rendering continues even when the folder cannot be listed.
        }
        return removed;
    }

    static List<Photo> shared(Context app,AlbumStore.Album album)throws IOException{
        List<Photo> raw=AlbumMedia.scan(app.getContentResolver(),album.folder());
        AlbumEdits state=get(app).snapshot(app.getContentResolver(),album,raw,true);
        if(state.images.isEmpty())return raw;
        List<Photo> all=new ArrayList<>(raw);
        for(Photo photo:raw){
            if(photo.pairedRaw())continue;
            Photo finished=state.image(photo);
            if(finished!=null&&state.edit(photo).visible)all.add(finished);
        }
        return all;
    }
    static Uri outputFolder(ContentResolver resolver,Uri tree,boolean create)throws IOException{
        try(Cursor rows=resolver.query(AlbumMedia.children(tree),new String[]{COLUMN_DOCUMENT_ID,
                COLUMN_DISPLAY_NAME,COLUMN_MIME_TYPE},null,null,null)){
            if(rows==null)throw new IOException("无法查询相册");
            while(rows.moveToNext()){
                if(SUBDIR.equals(rows.getString(1))&&MIME_TYPE_DIR.equals(rows.getString(2)))
                    return DocumentsContract.buildDocumentUriUsingTree(tree,rows.getString(0));
            }
        }
        return create?AlbumMedia.createFolder(resolver,tree,SUBDIR):null;
    }
}
