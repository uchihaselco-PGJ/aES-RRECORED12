package com.aesir.recorder;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.text.Text;

public final class RecorderScreen extends Screen {
    private ButtonWidget res,fps,bitrate,audio,hud,action,last;
    private int x,y,w;
    public RecorderScreen(){super(Text.literal("AesirRecorder"));}
    @Override public boolean shouldPause(){return false;}
    private ButtonWidget button(String label, int x, int y, int w, Runnable click) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(label), b-> {click.run(); refresh();})
                .dimensions(x,y,w,20).build());
    }
    @Override protected void init(){
        w=Math.min(310,width-16); x=(width-w)/2; y=Math.max(3,(height-232)/2);
        int half=(w-8)/2;
        res=button("",x+6,y+49,half-4,AesirRecorder::cycleResolution);
        fps=button("",x+half+6,y+49,w-half-12,AesirRecorder::cycleFps);
        bitrate=button("",x+6,y+73,half-4,AesirRecorder::cycleBitrate);
        hud=button("",x+half+6,y+73,w-half-12,AesirRecorder::toggleHud);
        audio=button("",x+6,y+97,w-12,AesirRecorder::cycleAudio);
        action=button("",x+6,y+132,w-12,()->{
            if(AesirRecorder.canStop()) AesirRecorder.stop();
            else if(!AesirRecorder.busy()) AesirRecorder.start(client);
        });
        button("Kayıt klasörünü aç",x+6,y+156,half-4,AesirRecorder::openFolder);
        last=button("Son videoyu aç",x+half+6,y+156,w-half-12,AesirRecorder::openVideo);
        button("Durumu kopyala",x+6,y+180,half-4,AesirRecorder::copyStatus);
        button("Kapat (ESC)",x+half+6,y+180,w-half-12,this::close);
        refresh();
    }
    private void refresh(){
        if(res==null)return;
        res.setMessage(Text.literal("Çözünürlük: "+AesirRecorder.height()+"p"));
        fps.setMessage(Text.literal("FPS: "+AesirRecorder.fps()));
        bitrate.setMessage(Text.literal("Bitrate: "+AesirRecorder.bitrate()+" Mbps"));
        audio.setMessage(Text.literal("Oyun + Voice Chat sesi: "+(AesirRecorder.audio()?"Açık":"Kapalı")));
        hud.setMessage(Text.literal("REC simgesi: "+(AesirRecorder.showHud()?"Açık":"Kapalı")));
        boolean busy=AesirRecorder.busy();
        res.active=fps.active=bitrate.active=audio.active=!busy;
        action.active=!busy||AesirRecorder.canStop();
        action.setMessage(Text.literal(AesirRecorder.canStop()?"■ Kaydı durdur":busy?"Video tamamlanıyor...":"● Kaydı başlat"));
        last.active=AesirRecorder.recentVideo()!=null;
    }
    @Override public void tick(){refresh();}
    @Override public void render(DrawContext c,int mx,int my,float delta){
        renderBackground(c,mx,my,delta);
        c.fill(x,y,x+w,y+230,0xF5141925);
        c.fill(x,y,x+w,y+2,0xFF44C8E7);
        c.drawCenteredTextWithShadow(textRenderer,"AesirRecorder",width/2,y+9,0xFFEFF7FF);
        c.drawCenteredTextWithShadow(textRenderer,AesirRecorder.phase()+"   "+AesirRecorder.timer(),width/2,y+25,
                AesirRecorder.canStop()?0xFFFF6565:0xFF8AD8EA);
        c.drawCenteredTextWithShadow(textRenderer,"Video süresi: "+AesirRecorder.videoTimer(),width/2,y+36,0xFFC5CDD9);
        String note=AesirRecorder.audio()?"Varsayılan ses çıkışı • İzinli konuşmaları kaydet.":"CPU x264 • MP4 • Ses kapalı";
        c.drawCenteredTextWithShadow(textRenderer,textRenderer.trimToWidth(note,w-12),width/2,y+120,0xFFAFC1D2);
        String status=AesirRecorder.status();
        c.drawCenteredTextWithShadow(textRenderer,textRenderer.trimToWidth(status,w-12),width/2,y+205,0xFFE7D6A1);
        String details=AesirRecorder.audioStatus();
        if(!details.isBlank()) c.drawCenteredTextWithShadow(textRenderer,textRenderer.trimToWidth(details,w-12),width/2,y+216,0xFFAFC1D2);
        super.render(c,mx,my,delta);
    }
}
