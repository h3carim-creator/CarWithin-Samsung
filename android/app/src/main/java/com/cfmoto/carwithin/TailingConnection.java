package com.cfmoto.carwithin;

import android.os.Build;
import android.util.Base64;
import org.json.JSONObject;
import java.io.*;
import java.net.*;
import java.nio.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import java.util.concurrent.*;
import javax.crypto.Cipher;

/** PXC Android TCP session for the supported Tailing and Zeeho displays. */
final class TailingConnection implements AutoCloseable {
    private final P2pController.Route route;
    private final MirrorSession.Listener listener;
    private final StreamProfile profile;
    private final List<Closeable> resources=new CopyOnWriteArrayList<>();
    private final ExecutorService threads=Executors.newCachedThreadPool();
    private final CountDownLatch identified=new CountDownLatch(1),videoArrived=new CountDownLatch(1),mediaStarted=new CountDownLatch(1);
    private String phoneId;
    private boolean videoPrefixSent;
    private volatile Socket reverseControl;
    private boolean zeeho(){return profile.transport()==StreamProfile.Transport.ZEEHO_TCP;}
    private boolean cfmoto(){return profile.transport()==StreamProfile.Transport.CFMOTO_TCP;}
    private String brand(){return cfmoto()?"春风":zeeho()?"极核":"台铃";}
    /** 春风仪表在媒体协商中上报的实际编码尺寸（宽,高,帧率）。握手完成后由 MirrorSession 读取以配置编码器。 */
    private volatile int negotiatedWidth,negotiatedHeight,negotiatedFps;
    public int negotiatedWidth(){return negotiatedWidth;}
    public int negotiatedHeight(){return negotiatedHeight;}
    public int negotiatedFps(){return negotiatedFps;}
    private volatile boolean closed;
    private volatile Socket video;
    private volatile IOException failure;
    private final android.content.Context context;
    private KeyPair keys;
    private volatile String instrumentIdentity;
    private volatile byte[] signedIdentity;
    TailingConnection(android.content.Context context,P2pController.Route route,StreamProfile profile,MirrorSession.Listener listener){this.context=context;this.route=route;this.profile=profile;this.listener=listener;}
    private <T extends Closeable> T track(T c)throws IOException {
        resources.add(c);if(closed){c.close();throw new IOException("台铃会话已停止");}return c;
    }
    void start()throws Exception {
        loadIdentity();
        // All listeners must exist before announcing the phone to the instrument.
        for(int port:new int[]{10922,10921,10920}) {
            ServerSocket server=track(new ServerSocket());server.setReuseAddress(true);
            try{server.bind(new InetSocketAddress(route.local(),port));}
            catch(BindException e){throw new IOException(brand()+" TCP "+port+"被占用，请退出官方App投屏后重试",e);}
            threads.execute(()->accept(server,port));
        }
        listener.stats(brand()+" Wi-Fi 已连接 · 正在协商投屏会话");
        probe();
        long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(20);
        while(!closed && failure==null && (identified.getCount()!=0||videoArrived.getCount()!=0||mediaStarted.getCount()!=0)) {
            if(System.nanoTime()>=deadline)throw new SocketTimeoutException(brand()+"会话未就绪，请退出官方投屏后重试；必要时重新连接仪表");
            Thread.sleep(50);
        }
        check();listener.log(brand()+"投屏会话已就绪：TCP10920，等待逐帧反馈");
    }
    private void loadIdentity()throws Exception {
        synchronized(TailingConnection.class) {
            android.content.SharedPreferences prefs=context.getSharedPreferences("tailing_identity", android.content.Context.MODE_PRIVATE);
            String pub=prefs.getString("public",null),priv=prefs.getString("private",null);
            if(pub!=null&&priv!=null) {
                KeyFactory f=KeyFactory.getInstance("RSA");
                keys=new KeyPair(f.generatePublic(new X509EncodedKeySpec(Base64.decode(pub,Base64.NO_WRAP))),f.generatePrivate(new PKCS8EncodedKeySpec(Base64.decode(priv,Base64.NO_WRAP))));
            } else {
                KeyPairGenerator g=KeyPairGenerator.getInstance("RSA");g.initialize(1024);keys=g.generateKeyPair();
            }
            phoneId=prefs.getString("phone_id",null);if(phoneId==null)phoneId=UUID.randomUUID().toString();
            if(!prefs.edit().putString("public",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
                    .putString("private",Base64.encodeToString(keys.getPrivate().getEncoded(),Base64.NO_WRAP)).putString("phone_id",phoneId).commit())
                throw new IOException("无法保存台铃本机身份");
        }
    }
    /** 向仪表 10930 发探测帧。仪表刚进投屏模式或上次会话异常结束后，端口可能尚未重新监听，需多次重试。 */
    private void probe()throws Exception {
        IOException last=null;
        final int attempts=8;
        for(int attempt=1;attempt<=attempts;attempt++) {
            try {
                Socket s=outbound(10930);
                try {
                    s.getOutputStream().write(TailingProtocol.message(0x70000010,
                        new JSONObject().put("phoneType","Android").put("packageName",context.getPackageName()).toString()));
                    TailingProtocol.Message reply=TailingProtocol.read(s.getInputStream(),zeeho()||cfmoto());
                    String text=new String(reply.payload(),StandardCharsets.UTF_8);
                    listener.log(brand()+"探测#"+attempt+" ← 0x"+Integer.toHexString(reply.command())+" "+text);
                    if(reply.command()!=0x70000011||!json(reply).optBoolean("status"))
                        throw new IOException("仪表拒绝了投屏探测："+text);
                    listener.log(brand()+"仪表同意投屏，等待回连 10922/10921/10920");
                    return;
                } finally { s.close(); }
            } catch(IOException e) {
                last=e;
                listener.log(brand()+"探测仪表 "+route.remote().getHostAddress()+":10930 第 "+attempt+" 次失败："+e.getMessage());
                if(attempt<attempts)try{Thread.sleep(1500);}catch(InterruptedException ie){Thread.currentThread().interrupt();throw new IOException("探测被中断",ie);}
            }
        }
        throw new IOException(brand()+"探测仪表 "+route.remote().getHostAddress()+":10930 连续 "+attempts+" 次失败（ECONNREFUSED）。请在仪表上退出投屏页面后重新进入，确保官方App已完全退出，再重试");
    }
    private Socket outbound(int port)throws IOException {
        Socket s=track(new Socket());if(route.network()!=null)route.network().bindSocket(s);
        s.bind(new InetSocketAddress(route.local(),0));s.connect(new InetSocketAddress(route.remote(),port),3000);s.setSoTimeout(3000);return s;
    }
    private void accept(ServerSocket server,int port) {
        try {
            while(!closed) {
                Socket s=track(server.accept());
                if(!route.remote().equals(s.getInetAddress())){s.close();continue;}
                s.setTcpNoDelay(true);
                listener.log(brand()+"★ 仪表回连 TCP"+port);
                if(port==10920){s.setSoTimeout(5000);if(video!=null){s.close();continue;}video=s;videoArrived.countDown();}
                else {
                    // 控制/媒体通道对齐 iPhone 原版：首字节无限等待（soTimeout=0）。
                    // 握手阶段由 start() 的 20 秒 deadline 兜底；推帧阶段的仪表存活由 10920 逐帧请求的
                    // 5 秒超时检测。绝不能用固定超时——控制通道握手完成后仪表不再发命令，
                    // 固定 60 秒会在 60 秒后误判 Read timed out 主动断连（真机表现为每 60 秒重连一次）。
                    s.setSoTimeout(0);
                    threads.execute(()->handle(s,port));
                }
            }
        }catch(Exception e){fail(e);}
    }
    private void handle(Socket s,int port) {
        try {
            if(port==10921) { auxiliary(s);return; }
            InputStream in=s.getInputStream();OutputStream out=s.getOutputStream();
            while(!closed) {
                TailingProtocol.Message m=TailingProtocol.read(in,zeeho()||cfmoto());int cmd=m.command();String response=null;boolean reply=true;
                switch(cmd) {
                    case 0x10000:case 0x20000:case 0x10740:case 0x10040:case 0x70000000:break;
                    case 0x10690:case 0x10780:case 0x103e0:
                        if(!zeeho() && !cfmoto())throw new IOException("意外的 PXC 能力消息");
                        if(cfmoto() && cmd==0x103e0){
                            // 对齐 iPhone 原版 checkSerialNumber：必须先回空 ack 0x103e1，
                            // 再主动发 0x201c0。缺这个 ack 仪表不会进入媒体配置阶段，约 10 秒后 EOF 断连。
                            sendControl(s,cmd+1,null); // 0x103e1 空确认
                            JSONObject snInfo=new JSONObject();
                            try{snInfo=new JSONObject(new String(m.payload(),StandardCharsets.UTF_8));}catch(Exception ignored){}
                            String sn=snInfo.optString("sn","");
                            sendControl(s,0x201c0,new JSONObject().put("isOk",true).put("errCode",0)
                                .put("errMsg","").put("id",sn).put("client_set","easy_conn").toString());
                            reply=false;listener.log(brand()+" SN 校验通过（已回 0x103e1 + 0x201c0）");
                        }
                        break;
                    case 0x0:case 0x20591:case 0x70000001:reply=false;break;
                    case 0x10010:
                        JSONObject info=json(m);
                        String name=info.optString("HUName");
                        if(name.isEmpty())name=info.optString("huName");
                        if(cfmoto()) {
                            if(!DeviceCatalog.cfmotoCandidate(name))throw new IOException("春风仪表身份不匹配："+name);
                        } else if(zeeho()) {
                            if(!route.target().name().equals(name) || !DeviceCatalog.zeehoCandidate(name) || !info.optBoolean("supportScreenMirroring"))
                                throw new IOException("仪表身份或投屏能力与所选配置不一致");
                        } else if(!"TL-DASH-V2".equals(name))throw new IOException("仪表身份或投屏能力与所选配置不一致");
                        String huid=info.optString("HUID");if(huid.isEmpty())huid=info.optString("huid");
                        if(huid.isEmpty())throw new IOException("仪表未提供会话身份");
                        instrumentIdentity=huid;response=phoneInfo(huid);identified.countDown();listener.log(brand()+"能力已核对："+name);break;
                    case 0x10450:
                        long time=System.currentTimeMillis();response=new JSONObject().put("time",time).put("currentTime",time+TimeZone.getDefault().getOffset(time)).put("currentTimeZone",TimeZone.getDefault().getID()).toString();break;
                    case 0x80000010:reply=false;break;
                    // 这些是响应包（请求码+1），不再回应，避免往返循环。与 iPhone 原版一致。
                    case 0x20021:case 0x20031:case 0x204c1:case 0x20491:
                    case 0x20051:case 0x205a1:
                        reply=false;break;
                    default:
                        // 春风/极核：这些是通知类命令，MotoPlay 要求回一个"保持 identifier 的空 ack"，
                        // 否则仪表一直等确认，约 10 秒后主动断开（日志表现为此命令后 EOFException）。
                        // 对齐 iPhone 原版 TailingProtocol.zeehoExtensionReply 的命令清单。
                        if((cfmoto()||zeeho()) && (cmd==0x10470||cmd==0x104a0||cmd==0x103b0||cmd==0x103a0||cmd==0x10020)) {
                            sendControl(s,cmd+1,null,m.identifier());
                            listener.log(brand()+"会话通知 0x"+Integer.toHexString(cmd)+" 已回 0x"+Integer.toHexString(cmd+1)+" 确认（identifier="+m.identifier()+"）");
                            reply=false;break;
                        }
                        // 车上按键/未知命令可能从这条通道下来：只记日志、不中断会话（与 iPhone 原版一致）。
                        String payloadText=new String(m.payload(),StandardCharsets.UTF_8);
                        if(payloadText.length()>120)payloadText=payloadText.substring(0,120);
                        listener.log(brand()+"会话命令 0x"+Integer.toHexString(cmd)+"（未处理，已忽略）"
                            +(payloadText.isEmpty()?"":" payload="+payloadText));
                        reply=false;break;
                }
                if(reply)sendControl(s,cmd+1,response);
                if(cmd==0x20000 && zeeho()) {
                    reverseControl=s;
                    sendControl(s,0x20590,"{\"control\":1}");
                    threads.execute(()->zeehoKeepalive(s));
                } else if(cmd==0x20000) {
                    sendControl(s,0x20490,"{\"status\":0}");
                    sendControl(s,0x20020,display(2));
                    // Full-frame mirroring uses SAME mode while the host's native navigation UI is backgrounded.
                    sendControl(s,0x20030,display());
                    sendControl(s,0x20050,null);
                    sendControl(s,0x205a0,"{\"isMaskVisible\":false}");
                    // Reverse control receives replies, not the instrument's primary-channel heartbeats.
                    // Keep it active as in the successful capture, even for a static image source.
                    threads.execute(()->{
                        try{while(!closed&&!s.isClosed()){Thread.sleep(2000);sendControl(s,0x20030,display());}}
                        catch(Exception e){fail(e);}
                    });
                }
            }
        }catch(Exception e){fail(e);}
    }
    private void zeehoKeepalive(Socket s) {
        try {
            while(!closed && !s.isClosed()) {
                Thread.sleep(1000);
                if(!closed)sendControl(s,0x70000000,null);
            }
        } catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(IOException e){fail(e);}
    }
    private void sendControl(Socket s,int command,String json)throws IOException {
        sendControl(s,command,json,0);
    }
    private void sendControl(Socket s,int command,String json,int identifier)throws IOException {
        synchronized(s){s.getOutputStream().write(TailingProtocol.message(command,json,identifier));s.getOutputStream().flush();}
    }
    private String display()throws Exception {return display(1);}
    private String display(int mode)throws Exception {
        android.view.WindowManager windows = context.getSystemService(android.view.WindowManager.class);
        android.view.Display display = windows.getDefaultDisplay();
        android.graphics.Point size = new android.graphics.Point();
        display.getRealSize(size);
        int[] phone = {size.x, size.y, display.getRotation()};
        int width=mode==2?Math.min(phone[0],phone[1]):phone[0],height=mode==2?Math.max(phone[0],phone[1]):phone[1];
        return new JSONObject().put("displayRotation",mode==2?0:phone[2]).put("width",width).put("height",height)
                .put("enableAccessibility",false).put("enableAOAHid",false).put("mode",mode).toString();
    }
    private static JSONObject json(TailingProtocol.Message m)throws Exception{return new JSONObject(new String(m.payload(),StandardCharsets.UTF_8));}
    private String phoneInfo(String huid)throws Exception {
        Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");rsa.init(Cipher.ENCRYPT_MODE,keys.getPrivate());
        byte[] identity=huid.getBytes(StandardCharsets.UTF_8);if(identity.length>117)throw new IOException("仪表身份长度异常");
        signedIdentity=rsa.doFinal(identity);
        JSONObject j=new JSONObject().put("pxcVersion","1.0.2").put("phoneUUID",phoneId).put("phoneBrand",Build.BRAND).put("phoneModel",Build.MODEL)
            .put("phoneOsVersion",Integer.toString(Build.VERSION.SDK_INT)).put("phoneOs","Android").put("package",context.getPackageName())
            .put("versionCode",BuildConfig.VERSION_CODE).put("token",0).put("pubkey",Base64.encodeToString(keys.getPublic().getEncoded(),Base64.NO_WRAP))
            .put("encryptedHUID",Base64.encodeToString(signedIdentity,Base64.NO_WRAP)).put("bluetoothName",cfmoto()?"CarWithin":"").put("supportH264IFrame",zeeho()||cfmoto());
        if(cfmoto())j.put("supportFunction",0).put("appVersionFingerPrint","carwithin");
        else if(zeeho())j.put("supportFunctionEx",1073741952);
        else j.put("supportFunction",128);
        return j.toString();
    }
    private void auxiliary(Socket s)throws Exception {
        InputStream in=s.getInputStream();OutputStream out=s.getOutputStream();
        boolean configured=false;s.setSoTimeout(0);
        while(!closed) {
            TailingProtocol.Auxiliary request=TailingProtocol.readAuxiliary(in);
            int command=request.command(),token=request.token();byte[] payload=request.payload();
            // 心跳/空包（0 字节，如 0x40）不记日志，避免刷屏把关键日志冲掉；
            // 有实际 payload 的命令才记录，关键命令在下方 case 内另有专门日志。
            if(payload.length>0)listener.log(brand()+"配套通道 0x"+Integer.toHexString(command)+"（"+payload.length+" 字节）");
            switch(command) {
                case 16:
                    if(cfmoto()){
                        // 春风：payload 前 4 字节为 uint16LE 宽 + uint16LE 高，尺寸由仪表动态上报。
                        if(payload.length<4)throw new IOException("春风媒体配置缺少尺寸");
                        ByteBuffer cb=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
                        int w=cb.getShort()&65535,h=cb.getShort()&65535;
                        if(w<240||w>1920||h<240||h>1080)throw new IOException("春风媒体尺寸超出范围："+w+"×"+h);
                        long fps4=payload.length>=8?(cb.getInt()&0xFFFFFFFFL):0;
                        int fps=(fps4>=1&&fps4<=60)?(int)fps4:30;
                        int encoder=payload.length>=12?cb.getInt():2;if(encoder==0)encoder=2;
                        byte ext=payload.length>=30?payload[29]:0;
                        int aw=w&~1,ah=(h%2==0)?h:h+1;
                        negotiatedWidth=aw;negotiatedHeight=ah;negotiatedFps=fps;
                        byte[] cfmResp=ByteBuffer.allocate(9).order(ByteOrder.LITTLE_ENDIAN)
                            .putInt(encoder).putShort((short)aw).putShort((short)ah).put(ext).array();
                        out.write(TailingProtocol.auxiliary(17,token,cfmResp));out.flush();configured=true;
                        listener.log("春风媒体配置已回应："+w+"×"+h+"@"+fps+"fps → 编码 "+aw+"×"+ah);break;
                    }
                    if(payload.length<32)throw new IOException("台铃媒体配置过短");
                    int dimensions=ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).getInt();
                    int expected=zeeho()?(488<<16|1024):(272<<16|480);
                    if(dimensions!=expected)throw new IOException("仪表媒体参数与配置不符："+(dimensions&65535)+"×"+(dimensions>>>16));
                    if(!identified.await(5,TimeUnit.SECONDS))throw new IOException("媒体配置早于有效仪表身份");
                    byte[] echoed=Base64.decode(Arrays.copyOfRange(payload,32,payload.length),Base64.DEFAULT);
                    if(!Arrays.equals(echoed,signedIdentity))throw new IOException("台铃媒体身份回显不匹配");
                    Cipher rsa=Cipher.getInstance("RSA/ECB/PKCS1Padding");rsa.init(Cipher.DECRYPT_MODE,keys.getPublic());
                    if(!instrumentIdentity.equals(new String(rsa.doFinal(echoed),StandardCharsets.UTF_8)))throw new IOException("台铃媒体身份校验失败");
                    byte[] response=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(zeeho()?2:1).putShort((short)profile.width()).putShort((short)profile.height()).array();
                    out.write(TailingProtocol.auxiliary(17,token,response));out.flush();configured=true;
                    listener.log("台铃媒体配置已回应："+payload.length+"字节，身份回显核对通过");break;
                case 112:
                    if(!configured)throw new IOException("仪表在媒体配置前请求启动");
                    out.write(TailingProtocol.auxiliary(113,token,null));out.flush();mediaStarted.countDown();
                    listener.log("台铃媒体启动请求0x70已回应0x71");break;
                case 64:
                    out.write(TailingProtocol.auxiliary(65,token,null));out.flush();break;
                case 48:
                    out.write(TailingProtocol.auxiliary(49,token,ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putInt(5002).putInt(1).array()));out.flush();break;
                case 96:
                    // Only the captured single-frame pull mode is implemented; no movie credits.
                    out.write(TailingProtocol.auxiliary(97,token,"{\"supportFunction\":0}".getBytes(StandardCharsets.UTF_8)));out.flush();break;
                case 32:break; // Do not execute screen touch commands.
                default:
                    out.write(TailingProtocol.auxiliary(32514,token,null));out.flush();
                    listener.log("台铃配套通道暂不支持0x"+Integer.toHexString(command));break;
            }
        }
    }
    void send(byte[] jpeg)throws IOException {
        check();Socket s=video;if(s==null)throw new IOException("台铃视频通道未连接");
        s.setSoTimeout(5000);
        TailingProtocol.Auxiliary request=TailingProtocol.readAuxiliary(s.getInputStream());
        if(request.command()!=114||request.payload().length!=0)throw new IOException("台铃逐帧请求格式不匹配");
        TailingProtocol.writeJpeg(s.getOutputStream(),jpeg);
    }
    private int framesSent;
    void sendAvc(byte[] annexB)throws IOException {
        check();
        Socket s=video;
        if(s==null)throw new IOException(brand()+"视频通道未连接");
        s.setSoTimeout(5000);
        OutputStream out=s.getOutputStream();
        if(cfmoto()){
            // 春风：仪表用 auxiliary 114 逐帧拉取，回包即 [4字节长度][Annex-B]，无 feedback/prefix。
            TailingProtocol.Auxiliary req=TailingProtocol.readAuxiliary(s.getInputStream());
            if(req.command()!=114)throw new IOException("春风逐帧请求命令不匹配："+req.command());
            out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
            out.write(annexB);out.flush();
            framesSent++;
            // 前 5 帧记录用于确认推帧已启动，之后每 300 帧（约每 15 秒）记一次，避免刷屏。
            if(framesSent<=5||framesSent%300==0)listener.log("春风第 "+framesSent+" 帧 "+annexB.length+" 字节已送");
            return;
        }
        if(!TailingProtocol.feedback(TailingProtocol.exact(s.getInputStream(),8)))
            throw new IOException("极核逐帧请求格式不匹配");
        if(!videoPrefixSent){out.write(new byte[8]);videoPrefixSent=true;}
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(annexB.length).array());
        out.write(annexB);
        out.flush();
    }
    void cancelVideoRead() {
        Socket socket=video;
        // Wake a blocked frame request. The session worker still owns the control channel.
        if(socket!=null)try{socket.shutdownInput();}
        catch(IOException ignored){}
    }
    void finishMedia() {
        Socket control=reverseControl;
        if(!closed && control!=null)try{sendControl(control,0x20590,"{\"control\":0}");}
        catch(IOException ignored){}
    }
    private void check()throws IOException {if(failure!=null)throw failure;if(closed)throw new IOException("台铃会话已停止");}
    private void fail(Exception e){if(!closed){failure=e instanceof IOException?(IOException)e:new IOException(e);close();}}
    @Override public void close(){closed=true;for(Closeable c:resources)try{c.close();}catch(IOException ignored){}threads.shutdownNow();}
}
