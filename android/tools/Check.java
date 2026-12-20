package app.tagit;

import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.net.URL;
import java.nio.file.Files;
import java.security.cert.Certificate;
import java.util.Objects;
import java.util.UUID;

/** JVM-only checks. No network requests and no Android pairing key are used. */
public class Check {
    static final class Fake extends HttpsURLConnection {
        final ByteArrayOutputStream body=new ByteArrayOutputStream();
        int size;
        Fake() throws Exception {super(new URL("https://test.invalid/"));}
        public void setFixedLengthStreamingMode(int size) {this.size=size;}
        public OutputStream getOutputStream() {return body;}
        public void disconnect() { }
        public boolean usingProxy(){return false;}
        public void connect(){throw new AssertionError("No real connection");}
        public String getCipherSuite(){return "";}
        public Certificate[] getLocalCertificates(){return new Certificate[0];}
        public Certificate[] getServerCertificates(){return new Certificate[0];}
    }
    static void reject(String origin,String key,Pairing previous) {
        try {Pairing.parse(origin,key,previous);throw new AssertionError("Invalid pairing accepted");}
        catch(IllegalArgumentException expected) {}
    }

    /** Each script asserts the exact request order, including absence of extra POSTs. */
    static final class Script extends Sync<String> {
        final String[] steps;
        int index;
        String saved;
        boolean cancel;
        Script(String requests) { steps=requests.split(" "); }
        String next(String method) throws IOException {
            if (index>=steps.length || !steps[index].startsWith(method+":"))
                throw new AssertionError("Unexpected "+method+" at "+index+" in "+String.join(" ",steps));
            String value=steps[index++].substring(method.length()+1);
            if ("offline".equals(value)) throw new IOException("offline");
            if ("none".equals(value)) return null;
            if (Character.isDigit(value.charAt(0))) throw new TagApi.ResponseError(Integer.parseInt(value),"test");
            return value;
        }
        public String post() throws IOException { return next("POST"); }
        public String fetch() throws IOException { return next("GET"); }
        public String recent() throws IOException { return next("LIST"); }
        public String status(String item) { return item; }
        public void save(String item) { saved=item; }
        public void progress(String ignored) { }
        public void pause(int ms) throws InterruptedException {
            if(cancel) throw new InterruptedException("cancelled");
        }
    }
    static void scenario(Sync.Action action,String steps,String expected,String outcome) throws Exception {
        Script test=new Script(steps);
        test.cancel="cancel".equals(outcome);
        String actual="ok";
        try { test.run(action); }
        catch (InterruptedException e) { actual="cancel"; }
        catch (Sync.Missing e) { actual="missing"; }
        catch (TagApi.ResponseError e) { actual="http"+e.code; }
        catch (IOException e) { actual="offline"; }
        if(!actual.equals(outcome) || test.index!=test.steps.length || !Objects.equals(test.saved,expected))
            throw new AssertionError(action+" "+steps+" => "+actual+", saved="+test.saved+", calls="+test.index);
    }
    static void checkSync() throws Exception {
        if(Sync.next(false,"draft")!=Sync.Action.UPLOAD || Sync.next(true,"draft")!=Sync.Action.CHECK
                || Sync.next(true,"queued")!=Sync.Action.POLL || Sync.next(true,"running")!=Sync.Action.POLL
                || Sync.next(true,"error")!=Sync.Action.RETRY || Sync.next(false,"running")!=Sync.Action.UPLOAD)
            throw new AssertionError("Wrong action after reopening a draft or switching servers");
        scenario(Sync.Action.UPLOAD,"POST:done","done","ok");
        scenario(Sync.Action.UPLOAD,"POST:queued GET:running GET:done","done","ok");
        scenario(Sync.Action.UPLOAD,"POST:offline GET:404 GET:done","done","ok");
        scenario(Sync.Action.UPLOAD,"POST:502 GET:running GET:503 GET:done","done","ok");
        scenario(Sync.Action.UPLOAD,"POST:408 GET:404 GET:404 GET:404 LIST:none",null,"missing");
        scenario(Sync.Action.UPLOAD,"POST:offline GET:offline GET:offline GET:offline LIST:offline",null,"offline");
        scenario(Sync.Action.UPLOAD,"POST:queued GET:offline GET:offline GET:offline LIST:offline","queued","offline");
        scenario(Sync.Action.UPLOAD,"POST:401",null,"http401");
        scenario(Sync.Action.UPLOAD,"POST:409",null,"http409");
        scenario(Sync.Action.CHECK,"GET:offline GET:503 GET:done","done","ok");
        scenario(Sync.Action.CHECK,"GET:404 GET:404 GET:404 LIST:done","done","ok");
        scenario(Sync.Action.CHECK,"GET:404 GET:404 GET:404 LIST:none",null,"missing");
        scenario(Sync.Action.CHECK,"GET:404 GET:offline GET:404 LIST:none",null,"http404");
        scenario(Sync.Action.CHECK,"GET:401",null,"http401");
        scenario(Sync.Action.POLL,"GET:running GET:error","error","ok");
        scenario(Sync.Action.RETRY,"GET:done","done","ok");
        scenario(Sync.Action.RETRY,"GET:running GET:done","done","ok");
        scenario(Sync.Action.RETRY,"GET:error POST:queued GET:done","done","ok");
        scenario(Sync.Action.RETRY,"GET:error POST:offline GET:done","done","ok");
        scenario(Sync.Action.UPLOAD,"POST:queued","queued","cancel");
        Thread.currentThread().interrupt();
        try {
            new Script("unexpected").run(Sync.Action.UPLOAD);
            throw new AssertionError("Cancelled upload continued");
        } catch (InterruptedException expected) {
            // Cancellation before dispatch must not send any bytes.
        } finally { Thread.interrupted(); }
        System.out.println("Offline synchronization checks passed.");
    }
    public static void main(String[] args) throws Exception {
        checkSync();
        String key="DEMO_0123456789abcdefghijklmnop-";
        Pairing p=Pairing.parse("https://Example.com:443/#key="+key,"",null);
        if (!p.origin.equals("https://example.com") || !p.key.equals(key)) throw new AssertionError();
        if (!Pairing.parse("https://example.com","",p).key.equals(key)) throw new AssertionError();
        reject("",key,null);
        if (!Pairing.parse("https://example.com",key,null).key.equals(key)) throw new AssertionError();
        reject("https://other.invalid","",p);
        reject("http://example.com",key,p);
        reject("https://example.com/path",key,p);
        reject("https://example.com/?key=a",key,p);
        reject("https://example.com/#key=a",key,p);
        reject("https://user@example.com/",key,p);
        reject("https://example.com/",key+"\nA",p);
        reject("https://example.com/#key="+key,"other",p);

        Fake fake=new Fake();
        File f=new File(args[0],"test.png");
        Files.write(f.toPath(),new byte[]{0,1,2,13,10,97,98,99,-1});
        var upload=TagApi.class.getDeclaredMethod("upload",HttpsURLConnection.class,String.class,File.class,String.class,String.class);
        upload.setAccessible(true);
        upload.invoke(null,fake,UUID.randomUUID().toString(),f,"png","温暖的光\n细腻的线 💙");
        if(fake.body.size()!=fake.size || !"POST".equals(fake.getRequestMethod())) throw new AssertionError();
        try(FileOutputStream msg=new FileOutputStream(new File(args[0],"wire.mime"))) {
            msg.write(("Content-Type: "+fake.getRequestProperty("Content-Type")+"\r\n\r\n").getBytes("US-ASCII"));
            fake.body.writeTo(msg);
        }
        System.out.println("Pairing checks, HTTP method and byte length passed.");
    }
}
