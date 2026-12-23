package com.aesir.recorder;

import java.io.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.*;
import java.util.concurrent.locks.LockSupport;

/** No Minecraft dependencies; this encoder can also be integration-tested with synthetic frames. */
final class EncodingSession {
    enum Phase { STARTING, RECORDING, SAVING, DONE, ERROR }
    record Options(int width, int height, int fps, int bitrate, boolean systemAudio) {}
    record Frame(int width, int height, byte[] rgba) {}
    private final Path directory;
    final Options options;
    private final AtomicReference<Frame> latest = new AtomicReference<>();
    volatile Phase phase = Phase.STARTING;
    volatile String message = "FFmpeg hazırlanıyor...";
    volatile String audioMessage = "";
    volatile Path result;
    volatile long startNanos, stopNanos, writtenFrames;
    private volatile boolean stopRequested;
    private volatile String captureFailure;
    private volatile Process videoProcess, audioProcess, muxProcess;
    private volatile WindowsLoopback loopback;
    private volatile long progress = System.nanoTime();
    private final Thread worker;
    private final boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    EncodingSession(Path directory, Options options) {
        this.directory = directory; this.options = options;
        worker = new Thread(this::run, "AesirRecorder-Encoder");
        worker.setDaemon(true);
    }
    void start() { worker.start(); }
    boolean acceptsFrames() { return !stopRequested && (phase == Phase.STARTING || phase == Phase.RECORDING); }
    boolean active() { return phase == Phase.STARTING || phase == Phase.RECORDING || phase == Phase.SAVING; }
    long elapsedSeconds() {
        long s = startNanos;
        if (s == 0) return 0;
        long end = stopNanos != 0 ? stopNanos : System.nanoTime();
        return Math.max(0, (end - s) / 1_000_000_000L);
    }
    void offer(Frame frame) { if (acceptsFrames()) latest.set(frame); }
    void stop() {
        if (!active() || stopRequested) return;
        stopNanos = System.nanoTime(); stopRequested = true;
        phase = Phase.SAVING; message = "Video tamamlanıyor...";
        WindowsLoopback audio=loopback; if(audio!=null)audio.requestStop(stopNanos);
        LockSupport.unpark(worker);
    }
    void captureError(String error) {
        captureFailure = error;
        stop();
    }
    void watchdog() {
        if (active() && System.nanoTime() - progress > TimeUnit.SECONDS.toNanos(muxProcess!=null?95:45)) {
            captureFailure = "FFmpeg yanıt vermedi. Daha düşük FPS/çözünürlük deneyin.";
            stop();
            for (Process p : Arrays.asList(videoProcess, audioProcess, muxProcess))
                if (p != null && p.isAlive()) p.destroyForcibly();
        }
    }
    void await(long millis) {
        try { worker.join(millis); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }
    static byte[] abgrToRgba(int[] pixels) {
        byte[] out = new byte[Math.multiplyExact(pixels.length, 4)];
        ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer().put(pixels);
        return out;
    }
    private void run() {
        Path raw = null, audio = null, stereo = null, mux = null;
        boolean loopbackOk = false;
        Tail vLog = new Tail(), aLog = new Tail(), mLog = new Tail();
        try {
            Files.createDirectories(directory);
            String ffmpeg = findFfmpeg();
            if(options.systemAudio&&!windows)audioMessage="Sistem sesi şu an yalnızca Windows'ta desteklenir.";
            progress = System.nanoTime();
            message = "İlk oyun karesi bekleniyor...";
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(12);
            Frame first = null;
            while (!stopRequested && (first = latest.getAndSet(null)) == null && System.nanoTime() < deadline)
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
            if (stopRequested) {
                if (captureFailure != null) throw new IOException(captureFailure);
                phase = Phase.DONE; message = "Kayıt başlamadan iptal edildi."; return;
            }
            if (first == null) throw new IOException("Oyun görüntüsü alınamadı. Dünyaya girip tekrar deneyin.");
            if (first.width <= 0 || first.height <= 0 || first.rgba.length != (long)first.width * first.height * 4)
                throw new IOException("Geçersiz görüntü boyutu.");
            String name = "Aesir_" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss_SSS")) + "_" + UUID.randomUUID().toString().substring(0, 4);
            Path destination = directory.resolve(name + ".mp4");
            raw = directory.resolve(name + ".video.part.mp4");
            audio = directory.resolve(name + ".audio.part.wav");
            stereo = directory.resolve(name + ".stereo.part.m4a");
            mux = directory.resolve(name + ".mux.part.mp4");
            List<String> cmd = videoCommand(ffmpeg, first.width, first.height, options, raw);
            videoProcess = launch(cmd, vLog);
            if(options.systemAudio && windows && !stopRequested){
                audioMessage="Oyun + Voice Chat: sistem sesi açılıyor...";
                try{
                    loopback=new WindowsLoopback(audio);
                    if(loopback.startAndWait()){
                        startNanos=loopback.startNanos;
                        audioMessage="Oyun + Voice Chat: WASAPI sistem sesi.";
                    }else{
                        audioMessage="WASAPI açılamadı: "+loopback.failure;
                        loopback.finish(System.nanoTime());
                    }
                }catch(Exception|LinkageError e){
                    audioMessage="WASAPI başlatılamadı: "+e.getMessage();
                }
                // DirectShow is a fallback only; the video never depends on an audio device.
                if(startNanos==0 && !stopRequested){
                    try{
                        String device=findStereoMix(ffmpeg);
                        if(device!=null){
                            audioProcess=launch(List.of(ffmpeg,"-hide_banner","-loglevel","warning","-y","-f","dshow",
                                "-i","audio="+device,"-vn","-c:a","aac","-b:a","192k",stereo.toString()),aLog);
                            audioMessage="Oyun + Voice Chat: Stereo Mix.";
                        }else audioMessage+=" | Stereo Mix yok; video sessiz kaydedilecek.";
                    }catch(Exception e){audioMessage+=" | Ses alınamadı; görüntü devam ediyor.";}
                }
            }
            if(startNanos==0)startNanos=System.nanoTime();
            if (!stopRequested) { phase = Phase.RECORDING; message = "Kayıt yapılıyor"; }
            Frame last = first;
            try (OutputStream out = new BufferedOutputStream(videoProcess.getOutputStream(), 256*1024)) {
                while (true) {
                    WindowsLoopback lb=loopback;
                    if(lb!=null && lb.startNanos!=0 && !lb.failure.isBlank() && audioMessage.startsWith("Oyun + Voice Chat: WASAPI"))
                        audioMessage="Ses yakalama hatası; görüntü devam ediyor: "+lb.failure;
                    long end = stopRequested ? stopNanos : System.nanoTime();
                    long targetFrames = Math.max(1, ((Math.max(0, end - startNanos) * options.fps) / 1_000_000_000L) + 1);
                    if (writtenFrames >= targetFrames) {
                        if (stopRequested) break;
                        if (!videoProcess.isAlive()) throw new IOException("FFmpeg erken kapandı.");
                        LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(2)); continue;
                    }
                    if (!videoProcess.isAlive()) throw new IOException("FFmpeg erken kapandı.");
                    if (targetFrames - writtenFrames > options.fps * 8L)
                        throw new IOException("Kodlayıcı yetişemiyor. 720p/30 FPS deneyin.");
                    Frame next = latest.getAndSet(null);
                    if (next != null) {
                        if (next.width != first.width || next.height != first.height) {
                            captureFailure = "Pencere boyutu değişti; kayıt durduruldu.";
                            stop(); // save frames captured at the original resolution
                        } else last = next;
                    }
                    out.write(last.rgba);
                    writtenFrames++;
                    progress = System.nanoTime();
                }
                out.flush();
            } finally {
                long audioEnd=stopNanos!=0?stopNanos:System.nanoTime();
                if(loopback!=null)loopbackOk=loopback.finish(audioEnd);
                stopAudio();
            }
            progress = System.nanoTime();
            if (!videoProcess.waitFor(35, TimeUnit.SECONDS)) {
                videoProcess.destroyForcibly(); throw new IOException("FFmpeg videoyu zamanında tamamlayamadı.");
            }
            if (videoProcess.exitValue() != 0 || writtenFrames == 0 || !usable(raw))
                throw new IOException("FFmpeg geçerli video oluşturamadı.");
            Path chosen = raw;
            Path sound=null;
            if(loopbackOk && loopback.packetCount>0 && usable(audio))sound=audio;
            else if(audioProcess!=null && !audioProcess.isAlive() && audioProcess.exitValue()==0 && usable(stereo))sound=stereo;
            if(sound!=null){
                try {
                    progress=System.nanoTime();
                    muxProcess=launch(muxCommand(ffmpeg,raw,sound,mux,(double)writtenFrames/options.fps),mLog);
                    if(!muxProcess.waitFor(90,TimeUnit.SECONDS)){muxProcess.destroyForcibly();throw new IOException("Ses birleştirme süresi aşıldı.");}
                    if(muxProcess.exitValue()!=0||!usable(mux))throw new IOException("Ses birleştirilemedi.");
                    chosen=mux; audioMessage="Oyun + Voice Chat sistem sesi eklendi.";
                }catch(Exception e){audioMessage="Ses birleştirilemedi; görüntü kaydedildi.";}
            }else if(options.systemAudio){
                if(loopback!=null&&loopback.failure.isBlank()&&loopback.packetCount==0)
                    audioMessage="Ses akışı alınamadı. Oyun ve Voice Chat aynı varsayılan ses çıkışında olmalı.";
                else if(loopback!=null&&!loopback.failure.isBlank())audioMessage="Ses kaydedilemedi: "+loopback.failure+" | Görüntü kaydedildi.";
                else audioMessage="Ses kaydedilemedi; görüntü kaydedildi.";
            }
            Files.move(chosen, destination);
            result = destination;
            for (Path temp : List.of(raw,audio,stereo,mux)) try { Files.deleteIfExists(temp); } catch (IOException ignored) {}
            if (stopNanos == 0) stopNanos = System.nanoTime();
            message = captureFailure != null ? captureFailure + " Video kaydedildi." : "Video başarıyla kaydedildi.";
            phase = Phase.DONE;
        } catch (Exception e) {
            if (stopNanos == 0) stopNanos = System.nanoTime();
            String detail = vLog.lastUseful();
            if (detail.isBlank()) detail = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            message = "Hata: " + (e.getMessage() == null ? "" : e.getMessage()) + (detail.equals(e.getMessage()) ? "" : " | " + detail);
            phase = Phase.ERROR;
        } finally {
            if(loopback!=null)loopback.requestStop(System.nanoTime());
            for (Process p : Arrays.asList(videoProcess, audioProcess, muxProcess)) if (p != null && p.isAlive()) p.destroyForcibly();
        }
    }
    private void stopAudio() {
        Process p = audioProcess;
        if (p == null || !p.isAlive()) return;
        try {
            p.getOutputStream().write('q'); p.getOutputStream().write('\n'); p.getOutputStream().flush();
            if (!p.waitFor(8, TimeUnit.SECONDS)) { p.destroyForcibly(); p.waitFor(2, TimeUnit.SECONDS); }
        } catch (Exception e) { p.destroyForcibly(); }
    }
    private static boolean usable(Path p) throws IOException { return Files.isRegularFile(p) && Files.size(p) > 512; }
    static List<String> videoCommand(String ffmpeg, int sourceW, int sourceH, Options o, Path output) {
        String w = String.valueOf(o.width), h = String.valueOf(o.height);
        return List.of(ffmpeg,"-hide_banner","-loglevel","warning","-y","-f","rawvideo","-pixel_format","rgba",
            "-video_size",sourceW+"x"+sourceH,"-framerate",String.valueOf(o.fps),"-i","pipe:0",
            "-an","-vf","scale="+w+":"+h+":force_original_aspect_ratio=decrease:force_divisible_by=2,pad="+w+":"+h+":(ow-iw)/2:(oh-ih)/2,setsar=1",
            "-c:v","libx264","-preset","ultrafast","-b:v",o.bitrate+"M","-maxrate",o.bitrate+"M","-bufsize",(o.bitrate*2)+"M",
            "-pix_fmt","yuv420p","-movflags","+faststart",output.toString());
    }
    static List<String> muxCommand(String ffmpeg,Path video,Path audio,Path output,double duration){
        return List.of(ffmpeg,"-hide_banner","-loglevel","warning","-y","-i",video.toString(),"-i",audio.toString(),
            "-map","0:v:0","-map","1:a:0","-c:v","copy","-c:a","aac","-b:a","192k","-af","apad",
            "-movflags","+faststart","-t",String.format(Locale.ROOT,"%.6f",duration),output.toString());
    }
    private static Process launch(List<String> command, Tail log) throws IOException {
        Process p = new ProcessBuilder(command).redirectErrorStream(true).start();
        Thread.ofPlatform().daemon().name("AesirRecorder-FFmpeg-output").start(() -> {
            try (BufferedReader br = p.inputReader(StandardCharsets.UTF_8)) {
                String line; while ((line = br.readLine()) != null) log.add(line);
            } catch (IOException ignored) {}
        });
        return p;
    }
    private static String runProbe(List<String> command) throws IOException, InterruptedException {
        Tail log = new Tail(); Process p = launch(command, log);
        try {
            if (!p.waitFor(6, TimeUnit.SECONDS)) { p.destroyForcibly(); throw new IOException("FFmpeg kontrolü zaman aşımı."); }
            // The output reader normally finishes immediately after process exit.
            Thread.sleep(100);
            return log.all();
        } finally { if (p.isAlive()) p.destroyForcibly(); }
    }
    private static String findFfmpeg() throws IOException, InterruptedException {
        List<String> candidates = new ArrayList<>(List.of("ffmpeg"));
        String local = System.getenv("LOCALAPPDATA");
        if (local != null) candidates.add(Path.of(local,"Microsoft","WinGet","Links","ffmpeg.exe").toString());
        String env = System.getenv("FFMPEG_PATH");
        if (env != null && !env.isBlank()) candidates.add(env);
        for (String candidate : candidates) try {
            if (runProbe(List.of(candidate,"-version")).contains("ffmpeg version")) return candidate;
        } catch (IOException ignored) {}
        throw new IOException("FFmpeg bulunamadı. CMD: ffmpeg -version; launcher'ı yeniden açın.");
    }
    private static String findStereoMix(String ffmpeg) throws IOException, InterruptedException {
        String devices = runProbe(List.of(ffmpeg,"-hide_banner","-list_devices","true","-f","dshow","-i","dummy"));
        Matcher m = Pattern.compile("\"([^\"]+)\"\\s*\\(audio\\)",Pattern.CASE_INSENSITIVE).matcher(devices);
        while (m.find()) {
            String name = m.group(1), lower = name.toLowerCase(Locale.ROOT);
            if (lower.contains("stereo mix") || lower.contains("stereo karış") || lower.contains("what u hear")) return name;
        }
        return null; // never silently select a microphone or arbitrary input
    }
    static final class Tail {
        private final ArrayDeque<String> lines = new ArrayDeque<>();
        synchronized void add(String line) { if (lines.size() >= 100) lines.removeFirst(); lines.addLast(line); }
        synchronized String all() { return String.join("\n",lines); }
        synchronized String lastUseful() {
            for (Iterator<String> it = lines.descendingIterator(); it.hasNext();) {
                String s = it.next().strip(); if (!s.isEmpty() && !s.startsWith("frame=")) return s.length()>300 ? s.substring(0,300) : s;
            }
            return "";
        }
    }
}
