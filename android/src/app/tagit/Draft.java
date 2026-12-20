package app.tagit;

import android.content.Context;
import android.graphics.*;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

final class Draft {
    final File folder, image;
    volatile JSONObject meta;
    static final int MIB=1024*1024;

    private Draft(File folder, JSONObject meta) {
        this.folder=folder;
        this.image=new File(folder,"picture");
        this.meta=meta;
    }
    static File root(Context c) { return c.getDir("references", Context.MODE_PRIVATE); }
    AtomicFile state() { return new AtomicFile(new File(folder,"item.json")); }
    String note() { return meta.optString("note"); }
    JSONObject result() { return meta.optJSONObject("receipt"); }
    String status() { return result()==null?"draft":result().optString("status"); }
    boolean complete() { return status().equals("done"); }
    boolean unconfirmed() { return result()==null && meta.has("origin"); }
    Sync.Action action(Pairing config) {
        return Sync.next(config.origin.equals(meta.optString("origin")),status());
    }
    static final class StorageError extends IOException {
        StorageError(Exception cause) {super(cause);}
    }
    void setUpload(String origin, JSONObject receipt, boolean newId) throws StorageError {
        try {
            JSONObject changed=new JSONObject(meta.toString());
            if(newId)changed.put("id",UUID.randomUUID().toString());
            if(origin==null)changed.remove("origin");else changed.put("origin",origin);
            if(receipt==null)changed.remove("receipt");else changed.put("receipt",receipt);
            update(changed);
        } catch(Exception e) {throw new StorageError(e);}
    }
    synchronized void update(JSONObject changed) throws IOException {
        JSONObject previous=meta;
        meta=changed;
        try { save(); } catch (IOException e) {meta=previous;throw e;}
    }
    void save() throws IOException {
        AtomicFile f=state();
        FileOutputStream out=f.startWrite();
        try {
            out.write(meta.toString().getBytes(StandardCharsets.UTF_8));
            f.finishWrite(out);
        } catch (IOException e) {
            f.failWrite(out);
            throw e;
        }
    }
    void forget() {
        state().delete();
        image.delete();
        folder.delete();
    }
    static List<Draft> list(Context c) {
        List<Draft> result=new ArrayList<>();
        File[] dirs=root(c).listFiles();
        if(dirs==null) return result;
        for(File folder:dirs) {
            try {
                AtomicFile f=new AtomicFile(new File(folder,"item.json"));
                JSONObject meta=new JSONObject(new String(f.readFully(),StandardCharsets.UTF_8));
                Draft item=new Draft(folder,meta);
                if(item.image.isFile()) result.add(item);
            } catch(Exception ignored) { /* partial imports are not published */ }
        }
        Collections.sort(result,(a,b)->Long.compare(b.meta.optLong("date"),a.meta.optLong("date")));
        return result;
    }
    private static BitmapFactory.Options inspect(File file) throws IOException {
        BitmapFactory.Options opts=new BitmapFactory.Options();
        opts.inJustDecodeBounds=true;
        BitmapFactory.decodeFile(file.toString(),opts);
        if(opts.outHeight<1 || opts.outWidth<1 || (long)opts.outWidth * opts.outHeight>120_000_000L)
            throw new IOException("不支持这种图片或尺寸太大。");
        opts.inJustDecodeBounds=false;
        return opts;
    }
    static Bitmap read(File file,int edge) throws IOException {
        BitmapFactory.Options opts=inspect(file);
        opts.inSampleSize=1;
        while(Math.max(opts.outHeight,opts.outWidth)/opts.inSampleSize>edge) opts.inSampleSize*=2;
        Bitmap bitmap=BitmapFactory.decodeFile(file.toString(),opts);
        if(bitmap==null) throw new IOException("无法读取图片。");
        int direction=1;
        try {
            direction=new ExifInterface(file.toString()).getAttributeInt(ExifInterface.TAG_ORIENTATION,1);
        } catch(Exception ignored) { }
        Matrix transform=new Matrix();
        switch(direction) {
            case 2: transform.setScale(-1,1);break;
            case 3: transform.setRotate(180);break;
            case 4: transform.setScale(1,-1);break;
            case 5: transform.setRotate(90);transform.postScale(-1,1);break;
            case 6: transform.setRotate(90);break;
            case 7: transform.setRotate(-90);transform.postScale(-1,1);break;
            case 8: transform.setRotate(-90);break;
            default: return bitmap;
        }
        Bitmap rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),transform,true);
        if(rotated!=bitmap) bitmap.recycle();
        return rotated;
    }
    static Draft capture(Context c,Uri uri) throws Exception {
        if(uri==null || !"content".equals(uri.getScheme()) || uri.getAuthority()==null)
            throw new IOException("请分享实际的图片文件。");
        File temporary=File.createTempFile("import-", ".tmp", c.getCacheDir());
        Draft item=new Draft(new File(root(c),UUID.randomUUID().toString()),new JSONObject());
        boolean committed=false;
        try {
            try(InputStream in=c.getContentResolver().openInputStream(uri);
                OutputStream out=new BufferedOutputStream(new FileOutputStream(temporary))) {
                if(in==null) throw new IOException();
                byte[] buffer=new byte[65536];
                int length=0;
                for(int count; (count=in.read(buffer))!=-1; ) {
                    if((length+=count)>40*MIB) throw new IOException("图片超过 40 MiB。");
                    out.write(buffer,0,count);
                }
            }
            BitmapFactory.Options opts=inspect(temporary);
            String mime=opts.outMimeType;
            boolean accepted="image/jpeg".equals(mime)||"image/png".equals(mime)
                    ||"image/webp".equals(mime)||"image/bmp".equals(mime);
            if(!item.folder.mkdir()) throw new IOException();
            if(accepted && temporary.length()<=16*MIB && Math.max(opts.outWidth,opts.outHeight)<=20000
                    && (long)opts.outWidth*opts.outHeight<=36_000_000L) {
                if(!temporary.renameTo(item.image)) throw new IOException();
            } else {
                Bitmap scaled=read(temporary,2048);
                try (FileOutputStream out=new FileOutputStream(item.image)) {
                    boolean alpha=scaled.hasAlpha();
                    mime=alpha?"image/png":"image/jpeg";
                    if(!scaled.compress(alpha?Bitmap.CompressFormat.PNG:Bitmap.CompressFormat.JPEG,94,out))
                        throw new IOException();
                } finally {scaled.recycle();}
                if(item.image.length()>16*MIB) throw new IOException();
                item.meta.put("converted",true);
            }
            read(item.image,160).recycle();
            item.meta.put("date",System.currentTimeMillis()).put("note","")
                    .put("id",UUID.randomUUID().toString()).put("type",mime.substring(6));
            item.save();
            committed=true;
            return item;
        } finally {
            temporary.delete();
            if(!committed) item.forget();
        }
    }
}
