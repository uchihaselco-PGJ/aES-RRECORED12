package com.aesir.recorder;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
/** Synthetic WASAPI-compatible WAV and real FFmpeg AAC mux test. No Windows device is required. */
public final class AudioSmokeTest {
    public static void main(String[] args)throws Exception{
        Path dir=Path.of(args[0]);Files.createDirectories(dir);
        try(var g=WindowsLoopback.guid("00000003-0000-0010-8000-00aa00389b71")){
            byte[] expected={3,0,0,0,0,0,16,0,(byte)128,0,0,(byte)170,0,56,(byte)155,113};
            if(!Arrays.equals(g.getByteArray(0,16),expected))throw new AssertionError("GUID byte layout");
        }
        Path wav=dir.resolve("synthetic-float.wav");
        ByteBuffer format=ByteBuffer.allocate(40).order(ByteOrder.LITTLE_ENDIAN);
        format.putShort((short)0xFFFE).putShort((short)2).putInt(48000).putInt(384000)
            .putShort((short)8).putShort((short)32).putShort((short)22).putShort((short)32).putInt(3);
        try(var g=WindowsLoopback.guid("00000003-0000-0010-8000-00aa00389b71")){
            format.put(g.getByteArray(0,16));
        }
        try(WaveFile file=new WaveFile(wav,format.array())){
            ByteBuffer samples=ByteBuffer.allocate(48000*8).order(ByteOrder.LITTLE_ENDIAN);
            for(int i=0;i<48000;i++){float v=(float)(Math.sin(i*2*Math.PI*440/48000)*.1);samples.putFloat(v).putFloat(v);}
            file.padTo(4800);file.append(samples.array(),0,samples.array().length);file.padTo(96000);
            if(file.frames()!=96000)throw new AssertionError("WAV frame count");
        }
        Path video=dir.resolve("test-video.mp4"), muxed=dir.resolve("test-audio-video.mp4");
        int status=new ProcessBuilder("ffmpeg","-hide_banner","-loglevel","error","-y","-f","lavfi","-i",
                "color=c=blue:s=320x180:r=30","-t","2","-c:v","libx264","-pix_fmt","yuv420p",video.toString()).inheritIO().start().waitFor();
        if(status!=0)throw new AssertionError("video generation");
        status=new ProcessBuilder(EncodingSession.muxCommand("ffmpeg",video,wav,muxed,2)).inheritIO().start().waitFor();
        if(status!=0||Files.size(muxed)<1000)throw new AssertionError("Audio mux");
        System.out.println("SUCCESS: endpoint float WAV, GUID layout, and H.264/AAC MP4 mux");
    }
}
