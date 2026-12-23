package com.aesir.recorder;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.client.util.ScreenshotRecorder;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;
import java.awt.Desktop;
import java.io.IOException;
import java.nio.file.*;
import java.util.Locale;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;

public final class AesirRecorder implements ClientModInitializer {
    private static KeyBinding menuKey;
    private static volatile EncodingSession session;
    private static int fps=60, height=1080, bitrate=12;
    private static boolean audio=false, showHud=true;
    private static long nextCapture;
    private static final AtomicReference<EncodingSession> screenshotPending = new AtomicReference<>();
    private static long pendingSince;
    private static Path lastVideo;
    private static String localStatus = "Kayıt için hazır.";
    private static EncodingSession.Phase lastPhase;

    @Override public void onInitializeClient() {
        loadSettings();
        menuKey = KeyBindingHelper.registerKeyBinding(new KeyBinding("key.aesir_recorder.open",
                InputUtil.Type.KEYSYM, GLFW.GLFW_KEY_F8, KeyBinding.Category.MISC));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (menuKey.wasPressed()) {
                if (mc.currentScreen instanceof RecorderScreen screen) screen.close();
                else mc.setScreen(new RecorderScreen());
            }
            EncodingSession s = session;
            if (s != null) {
                if (mc.world == null && s.acceptsFrames()) s.stop();
                s.watchdog();
                if (lastPhase != s.phase) {
                    lastPhase = s.phase;
                    if (s.result != null) lastVideo = s.result;
                    if (mc.player != null && (s.phase == EncodingSession.Phase.RECORDING || s.phase == EncodingSession.Phase.DONE || s.phase == EncodingSession.Phase.ERROR))
                        mc.player.sendMessage(Text.literal("AesirRecorder: "+s.message), false);
                }
            }
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            EncodingSession s = session;
            if (s != null && s.active()) { s.stop(); s.await(10000); }
        });
        HudElementRegistry.addLast(Identifier.of("aesir_recorder","timer"), (context, counter) -> {
            EncodingSession s = session;
            if (showHud && s != null && s.active()) {
                String label = s.phase == EncodingSession.Phase.RECORDING ? "● REC  "+format(s.elapsedSeconds()) :
                        s.phase == EncodingSession.Phase.SAVING ? "MP4 kaydediliyor..." : "Kayıt hazırlanıyor...";
                MinecraftClient mc = MinecraftClient.getInstance();
                context.fill(5,5,17+mc.textRenderer.getWidth(label),21,0xD0181822);
                context.drawTextWithShadow(mc.textRenderer,label,10,9,0xFFFF6262);
            }
        });
    }

    /** Called after GameRenderer finishes rendering the complete game frame. */
    public static void captureFrame() {
        EncodingSession s = session;
        if (s == null || !s.acceptsFrames()) return;
        MinecraftClient mc = MinecraftClient.getInstance();
        if (mc.world == null || mc.currentScreen instanceof RecorderScreen) return;
        long now = System.nanoTime();
        if (screenshotPending.get() == s) {
            if (now - pendingSince > 5_000_000_000L) s.captureError("Görüntü yakalama zaman aşımına uğradı.");
            return;
        }
        if (now < nextCapture || !screenshotPending.compareAndSet(null,s)) return;
        long interval = 1_000_000_000L/s.options.fps();
        nextCapture = Math.max(now - interval, nextCapture) + interval;
        pendingSince = now;
        try {
            ScreenshotRecorder.takeScreenshot(mc.getFramebuffer(), image -> {
                try (image) {
                    if (s == session && s.acceptsFrames()) {
                        byte[] bytes = EncodingSession.abgrToRgba(image.copyPixelsAbgr());
                        s.offer(new EncodingSession.Frame(image.getWidth(),image.getHeight(),bytes));
                    }
                } catch (RuntimeException ex) {
                    if (s == session) s.captureError("Görüntü okunamadı: "+ex.getMessage());
                } finally { screenshotPending.compareAndSet(s,null); }
            });
        } catch (RuntimeException ex) {
            screenshotPending.compareAndSet(s,null);
            s.captureError("Görüntü alınamadı: "+ex.getMessage());
        }
    }
    static void start(MinecraftClient mc) {
        if (busy()) return;
        if (mc == null || mc.world == null) { localStatus="Önce bir Minecraft dünyasına gir."; return; }
        nextCapture = 0; screenshotPending.set(null); localStatus = ""; lastPhase = null;
        EncodingSession s = new EncodingSession(folder(),new EncodingSession.Options(height==720?1280:1920,height,fps,bitrate,audio));
        session=s; s.start();
        mc.setScreen(null);
    }
    static void stop() { EncodingSession s=session; if (s!=null) s.stop(); }
    static boolean busy() { return session!=null && session.active(); }
    static boolean canStop() { return session!=null && session.acceptsFrames(); }
    static String status() {
        if (!localStatus.isBlank()) return localStatus;
        return session==null?"Kayıt için hazır.":session.message;
    }
    static String audioStatus() { return session==null?"":session.audioMessage; }
    static String timer() { return format(session==null?0:session.elapsedSeconds()); }
    static String videoTimer() {
        EncodingSession s=session;
        return format(s==null?0:s.writtenFrames/s.options.fps());
    }
    static String format(long secs) { return String.format(Locale.ROOT,"%02d:%02d:%02d",secs/3600,(secs/60)%60,secs%60); }
    static String phase() { return session==null?"HAZIR":switch(session.phase) {
        case STARTING -> "HAZIRLANIYOR"; case RECORDING -> "REC"; case SAVING -> "KAYDEDİLİYOR"; case DONE -> "TAMAMLANDI"; case ERROR -> "HATA"; }; }
    static int fps() { return fps; } static int height() { return height; } static int bitrate() { return bitrate; }
    static boolean audio() { return audio; }
    static boolean showHud() { return showHud; }
    static void toggleHud(){ showHud=!showHud;saveSettings(); }
    static void cycleFps() { if(!busy()){fps=fps==60?30:60;saveSettings();} }
    static void cycleResolution() { if(!busy()){height=height==1080?720:1080;saveSettings();} }
    static void cycleBitrate() { if(!busy()){bitrate=bitrate==12?20:bitrate==20?8:12;saveSettings();} }
    static void cycleAudio() { if(!busy()){audio=!audio;saveSettings();} }
    static Path folder() { return MinecraftClient.getInstance().runDirectory.toPath().resolve("AesirRecorder").toAbsolutePath().normalize(); }
    static Path recentVideo() {
        if (lastVideo!=null && Files.isRegularFile(lastVideo)) return lastVideo;
        try(var stream=Files.list(folder())) {
            return stream.filter(p->p.getFileName().toString().endsWith(".mp4") && !p.getFileName().toString().endsWith(".part.mp4"))
                    .filter(Files::isRegularFile).max((a,b)->a.getFileName().compareTo(b.getFileName())).orElse(null);
        } catch(IOException e){return null;}
    }
    static void copyStatus() {
        String detail = status()+"\n"+audioStatus()+"\nKlasör: "+folder();
        MinecraftClient.getInstance().keyboard.setClipboard(detail);
        MinecraftClient mc=MinecraftClient.getInstance();
        if (mc.player!=null) mc.player.sendMessage(Text.literal("AesirRecorder: Durum kopyalandı."),false);
    }
    static void openFolder() { open(folder(),true); }
    static void openVideo() { Path p=recentVideo(); if(p!=null) open(p,false); else localStatus="Henüz tamamlanmış video yok."; }
    private static void open(Path p, boolean directory) {
        try {
            if(directory) Files.createDirectories(p);
            if(!Desktop.isDesktopSupported() || !Desktop.getDesktop().isSupported(Desktop.Action.OPEN))
                throw new IOException("Dosya açma desteklenmiyor.");
            Desktop.getDesktop().open(p.toFile()); localStatus="";
        } catch(Exception e) { localStatus="Açılamadı: "+p; }
    }
    private static Path config(){return MinecraftClient.getInstance().runDirectory.toPath().resolve("config/aesir-recorder.properties");}
    private static void loadSettings() {
        try(var in=Files.newInputStream(config())){
            Properties p=new Properties(); p.load(in);
            fps="30".equals(p.getProperty("fps"))?30:60;
            height="720".equals(p.getProperty("height"))?720:1080;
            bitrate=switch(p.getProperty("bitrate","12")){case "8"->8;case "20"->20;default->12;};
            audio=Boolean.parseBoolean(p.getProperty("audio","false"));
            showHud=Boolean.parseBoolean(p.getProperty("showHud","true"));
        } catch(IOException ignored){}
    }
    private static void saveSettings() {
        try {
            Path p=config(); Files.createDirectories(p.getParent()); Properties props=new Properties();
            props.setProperty("fps",String.valueOf(fps)); props.setProperty("height",String.valueOf(height));
            props.setProperty("bitrate",String.valueOf(bitrate)); props.setProperty("audio",String.valueOf(audio));
            props.setProperty("showHud",String.valueOf(showHud));
            try(var out=Files.newOutputStream(p)){props.store(out,"AesirRecorder");}
        } catch(IOException e){localStatus="Ayarlar diske kaydedilemedi.";}
    }
}
