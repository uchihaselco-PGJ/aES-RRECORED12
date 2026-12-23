package com.aesir.recorder;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;

/** WAV container for the actual Windows endpoint format; works with PCM, float and extensible format. */
final class WaveFile implements AutoCloseable {
    final int blockAlign, sampleRate;
    private final RandomAccessFile file;
    private final long dataSizeOffset, factOffset, dataStart;
    private long frames;
    private final byte[] silence;
    private boolean closed;
    WaveFile(Path path, byte[] format) throws IOException {
        if(format.length<16)throw new IOException("Geçersiz WASAPI ses biçimi.");
        ByteBuffer fmt=ByteBuffer.wrap(format).order(ByteOrder.LITTLE_ENDIAN);
        int tag=Short.toUnsignedInt(fmt.getShort(0));
        int channels=Short.toUnsignedInt(fmt.getShort(2));
        sampleRate=fmt.getInt(4);
        blockAlign=Short.toUnsignedInt(fmt.getShort(12));
        int bits=Short.toUnsignedInt(fmt.getShort(14));
        if(channels<1||channels>32||sampleRate<8000||sampleRate>384000||blockAlign<1||blockAlign>256||bits<8)
            throw new IOException("Desteklenmeyen WASAPI ses biçimi.");
        silence=new byte[Math.max(blockAlign, (65536/blockAlign)*blockAlign)];
        if(tag==1 && bits==8)Arrays.fill(silence,(byte)128);
        file=new RandomAccessFile(path.toFile(),"rw");
        try {
            file.setLength(0);
            four("RIFF"); le32(0); four("WAVE");
            four("fmt "); le32(format.length); file.write(format);
            if((format.length&1)!=0)file.write(0);
            if(tag!=1) {four("fact");le32(4);factOffset=file.getFilePointer();le32(0);}
            else factOffset=-1;
            four("data"); dataSizeOffset=file.getFilePointer();le32(0);dataStart=file.getFilePointer();
        } catch(IOException e){file.close();throw e;}
    }
    long frames(){return frames;}
    void append(byte[] data,int offset,int count)throws IOException {
        if(count<0||offset<0||(long)offset+count>data.length||count%blockAlign!=0)
            throw new IOException("Geçersiz ses paketi.");
        reserve(count);
        file.write(data,offset,count); frames+=count/blockAlign;
    }
    void padTo(long targetFrames)throws IOException {
        if(targetFrames<=frames)return;
        long bytes=Math.multiplyExact(targetFrames-frames,(long)blockAlign);
        reserve(bytes);
        while(bytes>0){int n=(int)Math.min(bytes,silence.length);file.write(silence,0,n);bytes-=n;frames+=n/blockAlign;}
    }
    private void reserve(long bytes)throws IOException{
        if(bytes<0||file.getFilePointer()+bytes>0xFFFF_FFF0L)throw new IOException("WAV dosya boyutu sınırına ulaşıldı.");
    }
    private void four(String tag)throws IOException{file.write(tag.getBytes(StandardCharsets.US_ASCII));}
    private void le32(long n)throws IOException{file.writeInt(Integer.reverseBytes((int)n));}
    @Override public void close()throws IOException{
        if(closed)return;closed=true;
        try{
            long bytes=frames*blockAlign;
            if((bytes&1)!=0)file.write(0);
            long end=file.getFilePointer();
            file.seek(dataSizeOffset);le32(bytes);
            if(factOffset>=0){file.seek(factOffset);le32(frames);}
            file.seek(4);le32(end-8);
        }finally{file.close();}
    }
}
