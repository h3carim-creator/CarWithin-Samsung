package com.cfmoto.carwithin;

/** 春风 450CLC 专用的编码/传输配置。 */
public record StreamProfile(int width, int height, int fps, int bitrate, int rotation, Scale scale, Codec codec, int jpegQuality, Transport transport) {
    public enum Codec { H264, JPEG }
    public enum Scale { FIT, CROP, STRETCH }
    /** 本发行版仅使用 CFMOTO_TCP（PXC 10920/10921/10922）。其余枚举值保留仅为反序列化兼容。 */
    public enum Transport { DIRECT, KCP, TAILING_TCP, ZEEHO_TCP, CFMOTO_TCP }

    /** 春风 450CLC 3.5 寸圆屏：H.264 over PXC(10920/10921/10922)。尺寸在握手时由仪表动态协商覆盖。 */
    public static StreamProfile cfmoto35(){return new StreamProfile(720,720,25,2500000,0,Scale.FIT,Codec.H264,80,Transport.CFMOTO_TCP);}

    public String label(){return "春风450CL-C H.264 / PXC";}

    /** 返回仅替换码率后的配置，用于按手机性能选择推流码率。 */
    public StreamProfile withBitrate(int newBitrate){return new StreamProfile(width,height,fps,newBitrate,rotation,scale,codec,jpegQuality,transport);}
    public String encode(){return width+","+height+","+fps+","+bitrate+","+rotation+","+scale.ordinal()+","+codec.ordinal()+","+jpegQuality+","+transport.ordinal();}
    public static StreamProfile decode(String text) {
        String[] v=text.split(",");
        if(v.length!=9)throw new IllegalArgumentException("配置字段不完整");
        return new StreamProfile(Integer.parseInt(v[0]),Integer.parseInt(v[1]),Integer.parseInt(v[2]),Integer.parseInt(v[3]),Integer.parseInt(v[4]),Scale.values()[Integer.parseInt(v[5])],Codec.values()[Integer.parseInt(v[6])],Integer.parseInt(v[7]),Transport.values()[Integer.parseInt(v[8])]);
    }
    public boolean requiresLevel4() { return avcLevel()>=40; }
    public int avcLevel() {
        int w=(width+15)/16,h=(height+15)/16,mb=w*h;
        if(mb<=1620 && mb*fps<=40500 && w*w<=1620*8 && h*h<=1620*8)return 30;
        if(mb<=3600 && mb*fps<=108000 && w*w<=3600*8 && h*h<=3600*8)return 31;
        return 40;
    }
    public StreamProfile {
        if(width<64||height<64||width>1920||height>1920||(long)width*height>2073600||width%2!=0||height%2!=0)
            throw new IllegalArgumentException("宽高须为64–1920之间的偶数，总像素不超过1920×1080");
        if(fps<5||fps>30||bitrate<250000||bitrate>8000000||rotation%90!=0||rotation<0||rotation>270||scale==null||codec==null||transport==null||jpegQuality<30||jpegQuality>95)
            throw new IllegalArgumentException("帧率5–30，码率250–8000kbps，旋转0/90/180/270度");
    }
    /** Output placement in display coordinates, independent of Android so scaling can be tested. */
    public float[] rect(int sourceWidth,int sourceHeight) {
        if(sourceWidth<=0||sourceHeight<=0)throw new IllegalArgumentException("源尺寸无效");
        int w=rotation%180==0?sourceWidth:sourceHeight,h=rotation%180==0?sourceHeight:sourceWidth;
        if(scale==Scale.STRETCH)return new float[]{0,0,width,height};
        float ratio=scale==Scale.FIT?Math.min((float)width/w,(float)height/h):Math.max((float)width/w,(float)height/h);
        float rw=w*ratio,rh=h*ratio;return new float[]{(width-rw)/2,(height-rh)/2,(width+rw)/2,(height+rh)/2};
    }
}
