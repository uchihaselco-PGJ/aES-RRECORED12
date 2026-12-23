package com.aesir.recorder;
import java.nio.file.*;
import java.util.Arrays;
public final class EncoderSmokeTest {
    public static void main(String[] args) throws Exception {
        Path dir=Path.of(args[0]); Files.createDirectories(dir);
        byte[] color=EncodingSession.abgrToRgba(new int[]{0xFF030201});
        if(!Arrays.equals(color,new byte[]{1,2,3,(byte)255}))throw new AssertionError("RGBA");
        EncodingSession s=new EncodingSession(dir,new EncodingSession.Options(1280,720,30,12,false));
        s.start();
        for(int i=0;i<100;i++){
            byte[] frame=new byte[320*180*4];
            for(int j=0;j<frame.length;j+=4){frame[j]=(byte)((j/4%320+i)&255);frame[j+1]=(byte)(i*3);frame[j+2]=(byte)100;frame[j+3]=(byte)255;}
            s.offer(new EncodingSession.Frame(320,180,frame));
            Thread.sleep(33);
        }
        s.stop(); s.await(50000);
        if(s.phase!=EncodingSession.Phase.DONE||s.result==null||Files.size(s.result)<512)throw new AssertionError(s.message);
        if(s.writtenFrames<45)throw new AssertionError("Not enough encoded frames "+s.writtenFrames);
        System.out.println("SUCCESS: "+s.result+" frames="+s.writtenFrames+" duration="+s.elapsedSeconds());
        EncodingSession cancel=new EncodingSession(dir,new EncodingSession.Options(1280,720,30,12,false));
        cancel.start();cancel.stop();cancel.await(10000);
        if(cancel.active()||cancel.result!=null)throw new AssertionError("Cancel");
        System.out.println("SUCCESS: cancel before first frame");
    }
}
