package com.aesir.recorder;

import com.sun.jna.Function;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.IntByReference;
import com.sun.jna.ptr.LongByReference;
import com.sun.jna.ptr.PointerByReference;
import com.sun.jna.win32.StdCallLibrary;
import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Windows shared-mode WASAPI loopback on the default multimedia playback endpoint.
 * No microphone, no injection/hooking of voice chat and no native FFmpeg WASAPI dependency.
 * COM pointers are created, used and released by the same capture thread.
 */
final class WindowsLoopback {
    private static final String CLSID_ENUM="BCDE0395-E52F-467C-8E3D-C4579291692E";
    private static final String IID_ENUM="A95664D2-9614-4F35-A746-DE8DB63617E6";
    private static final String IID_CLIENT="1CB9AD4C-DBFA-4C32-B178-C2F568A703B2";
    private static final String IID_CAPTURE="C8ADBD64-E71E-48A0-A4DE-185C395CD317";
    private static final int LOOPBACK=0x00020000;
    private static final int SILENT=0x2, TIMESTAMP_ERROR=0x4;
    public interface Ole32 extends StdCallLibrary {
        int CoInitializeEx(Pointer reserved,int flags);
        int CoCreateInstance(Pointer clsid,Pointer outer,int context,Pointer iid,PointerByReference object);
        void CoTaskMemFree(Pointer memory);
        void CoUninitialize();
    }
    public interface Kernel32 extends StdCallLibrary {
        int QueryPerformanceCounter(LongByReference value);
        int QueryPerformanceFrequency(LongByReference value);
    }

    private final Path output;
    private final CountDownLatch ready=new CountDownLatch(1);
    private final Thread thread;
    volatile long startNanos, packetCount;
    private volatile long endNanos;
    private volatile boolean stop;
    volatile boolean complete;
    volatile String failure="";
    WindowsLoopback(Path path){
        output=path;
        thread=Thread.ofPlatform().daemon().name("AesirRecorder-WASAPI").unstarted(this::record);
    }
    boolean startAndWait() throws InterruptedException {
        thread.start();
        if(!ready.await(4,TimeUnit.SECONDS)){requestStop(System.nanoTime());failure="WASAPI başlangıç zaman aşımı.";return false;}
        return startNanos!=0 && failure.isBlank() && !stop;
    }
    void requestStop(long when){if(endNanos==0)endNanos=when;stop=true;}
    boolean finish(long when){
        requestStop(when);
        try{thread.join(4000);}catch(InterruptedException e){Thread.currentThread().interrupt();}
        return complete && !thread.isAlive() && failure.isBlank();
    }

    // Windows GUID contains three little-endian integers followed by 8 bytes in network order.
    static Memory guid(String id){
        UUID u=UUID.fromString(id);long msb=u.getMostSignificantBits(),lsb=u.getLeastSignificantBits();
        Memory m=new Memory(16);
        m.setInt(0,(int)(msb>>>32)); m.setShort(4,(short)(msb>>>16));m.setShort(6,(short)msb);
        for(int i=0;i<8;i++)m.setByte(8+i,(byte)(lsb>>>(56-i*8)));
        return m;
    }
    private static int call(Pointer object,int slot,Object...args){
        Pointer vtable=object.getPointer(0);
        Function f=Function.getFunction(vtable.getPointer((long)slot*Native.POINTER_SIZE),Function.ALT_CONVENTION);
        Object[] params=new Object[args.length+1];params[0]=object;System.arraycopy(args,0,params,1,args.length);
        return f.invokeInt(params);
    }
    private static void check(int hr,String where)throws IOException{
        if(hr<0)throw new IOException(where+" (0x"+Integer.toHexString(hr)+")");
    }
    private static Pointer pointer(PointerByReference ref,String name)throws IOException{
        Pointer p=ref.getValue();if(p==null||Pointer.nativeValue(p)==0)throw new IOException(name+" bulunamadı.");return p;
    }
    private static void release(Pointer p){if(p!=null)try{call(p,2);}catch(RuntimeException ignored){}}

    private void record(){
        Ole32 ole=null; Pointer enumerator=null,device=null,client=null,capture=null,mix=null;
        boolean com=false,running=false;
        try{
            ole=Native.load("Ole32",Ole32.class);
            Kernel32 kernel=Native.load("Kernel32",Kernel32.class);
            check(ole.CoInitializeEx(null,2),"COM başlatma");
            com=true;
            PointerByReference ref=new PointerByReference();
            try(Memory clsid=guid(CLSID_ENUM);Memory iid=guid(IID_ENUM)){
                check(ole.CoCreateInstance(clsid,null,23,iid,ref),"Ses aygıtı listesi");
            }
            enumerator=pointer(ref,"Ses aygıtı listesi");
            // IMMDeviceEnumerator::GetDefaultAudioEndpoint(eRender, eMultimedia)
            ref=new PointerByReference();check(call(enumerator,4,0,1,ref),"Varsayılan oynatma aygıtı");
            device=pointer(ref,"Varsayılan oynatma aygıtı");
            ref=new PointerByReference();
            try(Memory iid=guid(IID_CLIENT)){check(call(device,3,iid,23,null,ref),"IAudioClient.Activate");}
            client=pointer(ref,"IAudioClient");
            ref=new PointerByReference();check(call(client,8,ref),"GetMixFormat");
            mix=pointer(ref,"Mix formatı");
            int extra=Short.toUnsignedInt(mix.getShort(16));
            if(extra>512)throw new IOException("Ses biçimi desteklenmiyor.");
            byte[] format=mix.getByteArray(0,18+extra);
            // AUDCLNT_SHAREMODE_SHARED, AUDCLNT_STREAMFLAGS_LOOPBACK, 100 ms buffer
            check(call(client,3,0,LOOPBACK,1_000_000L,0L,mix,null),"WASAPI loopback Initialize");
            ref=new PointerByReference();
            try(Memory iid=guid(IID_CAPTURE)){check(call(client,14,iid,ref),"IAudioCaptureClient");}
            capture=pointer(ref,"IAudioCaptureClient");
            LongByReference freq=new LongByReference(),qpc=new LongByReference();
            boolean hasQpc=kernel.QueryPerformanceFrequency(freq)!=0&&freq.getValue()>0;
            try(WaveFile wav=new WaveFile(output,format)){
                if(stop)return;
                if(hasQpc)hasQpc=kernel.QueryPerformanceCounter(qpc)!=0;
                double base100ns=hasQpc?qpc.getValue()*10_000_000.0/freq.getValue():0;
                check(call(client,10),"Ses kaydı Start"); running=true;
                startNanos=System.nanoTime(); ready.countDown();
                IntByReference next=new IntByReference(),count=new IntByReference(),flags=new IntByReference();
                LongByReference devicePos=new LongByReference(),qpcPos=new LongByReference();
                PointerByReference data=new PointerByReference();
                while(!stop){
                    check(call(capture,5,next),"GetNextPacketSize");
                    while(next.getValue()>0&&!stop){
                        count.setValue(0);flags.setValue(0);qpcPos.setValue(0);
                        check(call(capture,3,data,count,flags,devicePos,qpcPos),"GetBuffer");
                        int n=count.getValue();
                        try{
                            if(n<0||(long)n*wav.blockAlign>8*1024*1024)throw new IOException("Geçersiz ses paketi.");
                            if(n>0){
                                long at=wav.frames();
                                long elapsedFrames=Math.max(0,(long)((System.nanoTime()-startNanos)*(double)wav.sampleRate/1_000_000_000.0));
                                if(hasQpc && (flags.getValue()&TIMESTAMP_ERROR)==0 && qpcPos.getValue()!=0){
                                    long expected=Math.round((qpcPos.getValue()-base100ns)*wav.sampleRate/10_000_000.0);
                                    // Ignore implausible timestamps. Fill substantial gaps with silence.
                                    if(expected>=0 && expected<=elapsedFrames+wav.sampleRate/2 && expected>at+wav.sampleRate/25)
                                        at=expected;
                                }
                                wav.padTo(at);
                                if((flags.getValue()&SILENT)!=0)wav.padTo(at+n);
                                else{
                                    Pointer p=data.getValue();
                                    if(p==null)throw new IOException("Ses arabelleği boş.");
                                    byte[] bytes=p.getByteArray(0,Math.multiplyExact(n,wav.blockAlign));
                                    wav.append(bytes,0,bytes.length);
                                }
                                packetCount++;
                            }
                        }finally{if(n>0)check(call(capture,4,n),"ReleaseBuffer");}
                        check(call(capture,5,next),"GetNextPacketSize");
                    }
                    if(!stop)Thread.sleep(5);
                }
                check(call(client,11),"Ses kaydı Stop");running=false;
                long duration=Math.max(0,endNanos-startNanos);
                wav.padTo(Math.round(duration*(double)wav.sampleRate/1_000_000_000.0));
            }
            complete=startNanos!=0;
        }catch(Exception|LinkageError e){failure=e.getMessage()==null?e.getClass().getSimpleName():e.getMessage();}
        finally{
            ready.countDown();
            if(running&&client!=null)try{call(client,11);}catch(RuntimeException ignored){}
            release(capture);release(client);release(device);release(enumerator);
            if(mix!=null&&ole!=null)ole.CoTaskMemFree(mix);
            if(com&&ole!=null)ole.CoUninitialize();
        }
    }
}
