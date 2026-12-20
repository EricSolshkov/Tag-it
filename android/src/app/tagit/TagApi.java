package app.tagit;

import org.json.JSONException;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.*;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

final class TagApi {
    static final class ResponseError extends IOException {
        final int code;
        final boolean uploading;
        ResponseError(int code, String message) {this(code,message,false);}
        ResponseError(int code, String message,boolean uploading) {
            super(message);this.code=code;this.uploading=uploading;
        }
    }
    private static String friendly(int status) {
        switch (status) {
            case 401: case 403: return "连接密钥无效，请重新配对。";
            case 409: return "电脑上的同编号记录内容不同，已保留手机草稿。";
            case 400: case 413: case 415: case 422: return "图片或笔记不符合服务器要求，请尝试更小的 JPG 或 PNG。";
            case 429: return "服务器繁忙，请稍后重试。";
            case 404: return "请确认网址指向 Tag-it 服务。";
            default: return "服务器暂时不可用，请稍后重试。";
        }
    }
    private static void upload(HttpsURLConnection c, String id, File file, String type, String note) throws IOException {
        String boundary="tagit-"+UUID.randomUUID();
        String field="--"+boundary+"\r\nContent-Disposition: form-data; name=\"";
        byte[] start=(field+"id\"\r\n\r\n"+id+"\r\n"
                +field+"note\"\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n"+note+"\r\n"
                +field+"image\"; filename=\"picture."+type+"\"\r\nContent-Type: image/"+type+"\r\n\r\n")
                .getBytes(StandardCharsets.UTF_8);
        byte[] end=("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
        c.setFixedLengthStreamingMode((int)(start.length+file.length()+end.length));
        try(OutputStream out=c.getOutputStream(); InputStream in=new FileInputStream(file)){
            out.write(start);
            byte[] buffer=new byte[65536];
            for(int n; (n=in.read(buffer))!=-1;) out.write(buffer,0,n);
            out.write(end);
        }
    }
    private static JSONObject read(Pairing config, String path, String id, File file, String type, String note)
            throws IOException, JSONException {
        boolean get=file==null;
        HttpsURLConnection conn=(HttpsURLConnection)new URL(config.origin+"/api/items"+path).openConnection();
        try {
            conn.setConnectTimeout(get?6500:10000);
            conn.setReadTimeout(get?6500:30000);
            conn.setInstanceFollowRedirects(false);
            conn.setUseCaches(false);
            conn.setRequestProperty("Accept","application/json");
            conn.setRequestProperty("Authorization","Bearer "+config.key);
            if (!get) upload(conn,id,file,type,note);
            int status=conn.getResponseCode();
            if(status!=200 && status!=202) {
                if(status>=200 && status<300)throw new IOException("Incomplete receipt");
                throw new ResponseError(status,friendly(status)+" (HTTP "+status+")",!get);
            }
            int limit=path.startsWith("?")?1048576:262144;
            ByteArrayOutputStream result=new ByteArrayOutputStream();
            try(InputStream in=conn.getInputStream()){
                byte[] buffer=new byte[4096];
                for(int n;(n=in.read(buffer))!=-1;){
                    if(result.size()+n>limit) throw new IOException();
                    result.write(buffer,0,n);
                }
            }
            return new JSONObject(new String(result.toByteArray(),StandardCharsets.UTF_8));
        } finally {
            conn.disconnect();
        }
    }
    private static JSONObject validate(String id,JSONObject item) throws JSONException {
        String state=item.getString("status");
        if(!id.equals(item.optString("id")) || !("queued".equals(state)||"running".equals(state)
                ||"done".equals(state)||"error".equals(state))) throw new JSONException("Unexpected reply");
        if("done".equals(state))item.getJSONObject("tags");
        return item;
    }
    static JSONObject request(Pairing config,String id,File file,String type,String note) throws IOException {
        if(!UUID.fromString(id).toString().equals(id))throw new IOException();
        try {
            return validate(id,read(config,file==null?"/"+id:"",id,file,type,note));
        }catch(JSONException e){throw new IOException("Invalid receipt",e);}
    }
    static JSONObject recent(Pairing config,String id) throws IOException {
        try {
            JSONArray rows=read(config,"?limit=30",id,null,null,null).getJSONArray("items");
            for(int i=0;i<rows.length();i++) {
                JSONObject item=rows.getJSONObject(i);
                if(id.equals(item.optString("id")))return validate(id,item);
            }
            return null;
        }catch(JSONException e){throw new IOException("Invalid collection",e);}
    }
}
