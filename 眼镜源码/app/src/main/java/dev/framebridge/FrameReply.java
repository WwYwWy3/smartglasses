package dev.framebridge;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;
import org.json.JSONException;

/**
 * One reply consists of a JSON record, followed in preview mode by a complete
 * JPEG record. Both records use Wire's authenticated, ordered transport.
 */
public final class FrameReply {
    public static final int HEADER=12;
    public final byte[] json;
    public final JSONObject result;
    public final int width,height,rotation;
    // The image retains a 12-byte (frameId, corrected rotation) prefix.
    public final byte[] image;

    private FrameReply(JSONObject msg, byte[] json, byte[] image) throws JSONException {
        this.json=json;
        this.image=image;
        result=msg.getJSONObject("result");
        width=msg.getInt("width");
        height=msg.getInt("height");
        rotation=msg.getInt("rotation");
    }
    private static void validate(JSONObject msg, long id) throws JSONException, IOException {
        if (id<1 || msg.getLong("frameId")!=id) throw new IOException("结果序号不匹配");
        int w=msg.getInt("width"), h=msg.getInt("height"), angle=msg.getInt("rotation");
        if (w<=0 || h<=0 || (long)w*h>3000000 || angle<0 || angle>270 || angle%90!=0)
            throw new IOException("回传画面尺寸或方向无效");
        JSONObject result=msg.getJSONObject("result");
        result.getBoolean("preview");
        result.getJSONArray("boxes");
    }
    private static void checkImage(byte[] packet,long id) throws IOException {
        if (packet==null || packet.length<HEADER+4 || packet.length>Wire.MAX_FRAME ||
                ByteBuffer.wrap(packet).getLong()!=id || (packet[HEADER]&255)!=255 ||
                (packet[HEADER+1]&255)!=216) throw new IOException("回传图像或帧号无效");
    }
    // The phone owns this request buffer. Reusing its JPEG preserves every pixel
    // and avoids a second JPEG encode. Only the orientation header is updated.
    public static int send(Wire wire, JSONObject msg, byte[] packet) throws Exception {
        long id=msg.getLong("frameId");
        validate(msg,id);
        boolean full=msg.getJSONObject("result").getBoolean("preview");
        if (full) {
            checkImage(packet,id);
            ByteBuffer.wrap(packet).putInt(8,msg.getInt("rotation"));
        }
        byte[] json=msg.toString().getBytes(StandardCharsets.UTF_8);
        if (json.length>Wire.MAX_JSON) throw new IOException("JSON 超过 64 KiB");
        wire.send(json);
        if (full) wire.send(packet);
        return json.length+(full?packet.length:0);
    }
    public static FrameReply receive(Wire wire, long expectedId) throws Exception {
        byte[] json=wire.receive(Wire.MAX_JSON);
        JSONObject msg=new JSONObject(new String(json,StandardCharsets.UTF_8));
        validate(msg,expectedId);
        byte[] image=null;
        if (msg.getJSONObject("result").getBoolean("preview")) {
            image=wire.receive(Wire.MAX_FRAME);
            checkImage(image,expectedId);
            if (ByteBuffer.wrap(image).getInt(8)!=msg.getInt("rotation"))
                throw new IOException("回传图像方向不匹配");
        }
        return new FrameReply(msg,json,image);
    }
}
