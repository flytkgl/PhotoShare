package app.photoshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.net.Uri;
import android.provider.OpenableColumns;
import java.io.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.TreeMap;

/** Recipes reference immutable, private copies, so reusing a filename cannot change earlier edits. */
final class LutLibrary {
    private static final int MAX_BYTES=24*1024*1024;
    private final Context app;
    private final File directory;
    private final SharedPreferences names;
    private static String cachedKey;
    private static CubeLut cached;

    LutLibrary(Context context){
        app=context.getApplicationContext();
        directory=new File(app.getFilesDir(),"cube_filters");
        names=app.getSharedPreferences("cube_names",Context.MODE_PRIVATE);
    }

    String name(String key){return names.getString(key,"自定义 LUT");}
    Map<String,String> entries(){
        Map<String,String> entries=new TreeMap<>();
        for(String key:names.getAll().keySet())if(!key.startsWith("hidden_") && !names.getBoolean("hidden_"+key,false))
            entries.put(key,name(key));
        return entries;
    }
    void hide(String key){
        names.edit().putBoolean("hidden_"+key,true).apply();
    }

    String importCube(Uri uri)throws IOException {
        String title=uri.getLastPathSegment();
        try(Cursor row=app.getContentResolver().query(uri,new String[]{OpenableColumns.DISPLAY_NAME},null,null,null)){
            if(row!=null && row.moveToFirst() && !row.isNull(0))title=row.getString(0);
        }
        if(title==null || !title.toLowerCase(java.util.Locale.ROOT).endsWith(".cube"))
            throw new IOException("请选择 .cube 文件");
        title=title.substring(title.lastIndexOf('/')+1,title.length()-5).trim();
        if(title.isEmpty())title="自定义 LUT";
        if(title.length()>64)title=title.substring(0,64);
        if(!directory.isDirectory() && !directory.mkdirs() && !directory.isDirectory())
            throw new IOException("无法创建滤镜目录");
        MessageDigest digest;
        try{digest=MessageDigest.getInstance("SHA-256");}
        catch(NoSuchAlgorithmException e){throw new AssertionError(e);}
        File temp=File.createTempFile("import-", ".tmp",directory);
        try {
            try(InputStream in=app.getContentResolver().openInputStream(uri);
                OutputStream out=new FileOutputStream(temp)){
                if(in==null)throw new IOException("无法打开滤镜文件");
                byte[] block=new byte[32768];
                int length=0,line=0;
                for(int n;(n=in.read(block))!=-1;){
                    if(Thread.currentThread().isInterrupted())throw new InterruptedIOException();
                    if((length+=n)>MAX_BYTES)throw new IOException("滤镜文件超过 24 MB");
                    for(int i=0;i<n;i++){
                        if(block[i]=='\n'||block[i]=='\r')line=0;
                        else if(++line>16384)throw new IOException("LUT 单行过长");
                    }
                    digest.update(block,0,n);
                    out.write(block,0,n);
                }
            }
            CubeLut table=read(temp);
            String id=String.format(java.util.Locale.ROOT,"%064x",new java.math.BigInteger(1,digest.digest()));
            synchronized(LutLibrary.class){
                File target=new File(directory,id+".cube");
                if(!temp.renameTo(target))throw new IOException("无法保存滤镜，请检查存储空间");
                names.edit().putString(id,title).remove("hidden_"+id).apply();
                cachedKey=id;
                cached=table;
            }
            return id;
        }finally{if(temp.exists())temp.delete();}
    }
    private static CubeLut read(File file)throws IOException{
        try(InputStream in=new FileInputStream(file)){return CubeLut.read(in);}
    }
    CubeLut load(String key)throws IOException{
        if(!key.matches("[0-9a-f]{64}"))throw new IOException("滤镜标识无效");
        synchronized(LutLibrary.class){
            if(key.equals(cachedKey))return cached;
            File file=new File(directory,key+".cube");
            if(!file.isFile())throw new IOException("请重新导入滤镜「"+name(key)+"」");
            cached=read(file);
            cachedKey=key;
            return cached;
        }
    }
}
