package app.tagit;

import java.io.IOException;

/** One user action. Only UPLOAD and an explicitly requested RETRY may send bytes. */
abstract class Sync<T> {
    enum Action { UPLOAD, CHECK, POLL, RETRY }
    static final class Missing extends IOException { }
    static Action next(boolean sameServer,String state) {
        if(!sameServer)return Action.UPLOAD;
        // Version 0.1.0 already persisted the origin before its first POST.
        if("draft".equals(state))return Action.CHECK;
        return "error".equals(state)?Action.RETRY:Action.POLL;
    }

    void beforePost() throws IOException { }
    abstract T post() throws IOException;
    abstract T fetch() throws IOException;
    abstract T recent() throws IOException;
    abstract String status(T item);
    abstract void save(T item) throws IOException;
    void pause(int ms) throws InterruptedException { Thread.sleep(ms); }
    void progress(String message) { }

    private static void checkActive() throws InterruptedException {
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    private static boolean transientError(IOException e) {
        if(!(e instanceof TagApi.ResponseError))return true;
        int code=((TagApi.ResponseError)e).code;
        return code<100 || code>=500 || code==408 || code==425 || code==429;
    }
    private T lookup() throws IOException,InterruptedException {
        IOException last=null;
        int missing=0;
        for(int delay:new int[]{0,900,2200}) {
            checkActive();
            if(delay!=0)pause(delay);
            checkActive();
            try { return fetch(); }
            catch(IOException e) {
                if(e instanceof TagApi.ResponseError && ((TagApi.ResponseError)e).code==404)missing++;
                else if(!transientError(e))throw e;
                last=e;
                progress("暂时没有查到结果，正在重新查询…");
            }
        }
        checkActive();
        T match=recent();
        if(match!=null)return match;
        // Only repeated, consistent evidence of absence unlocks a manual upload.
        if(missing==3)throw new Missing();
        throw last;
    }
    final void run(Action action) throws IOException,InterruptedException {
        checkActive();
        T receipt=action==Action.UPLOAD?null:lookup();
        if(action==Action.UPLOAD || (action==Action.RETRY && "error".equals(status(receipt)))) {
            checkActive();
            progress(action==Action.RETRY?"正在重试打标…":"正在上传到电脑…");
            beforePost();
            checkActive();
            try { receipt=post(); }
            catch(IOException e) {
                if(!transientError(e))throw e;
                progress("未收到上传回执，正在核对电脑上的记录…");
                receipt=lookup();
            }
        }
        String previous="";
        for(int i=0;;i++) {
            checkActive();
            String state=status(receipt);
            if(!state.equals(previous)) {
                save(receipt);
                previous=state;
            }
            if("done".equals(state)||"error".equals(state)||i>=75)return;
            progress("queued".equals(state)?"电脑已收到，等待打标…":"Qwen3-VL 正在识别…");
            pause(1600);
            receipt=lookup();
        }
    }
}
