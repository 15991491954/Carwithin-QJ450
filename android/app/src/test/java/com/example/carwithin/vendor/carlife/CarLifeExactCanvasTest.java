package com.example.carwithin.vendor.carlife;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.OutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import org.junit.Test;

public class CarLifeExactCanvasTest {
    @Test public void exactCanvasAddsResolutionFeatureWithoutChangingTheDeviceInfoDialect() throws Exception {
        CarLifeLink link = link(false);
        preferExactCanvas(link);
        assertFeatures(link, true);
        assertFalse(field("officialDeviceInfo").getBoolean(link));
        assertFalse(field("deferredChannels").getBoolean(link));
        assertEquals(0, field("protocolMinor").getInt(link));
    }

    @Test public void defaultHostKeepsOnlyTheEncryptionFeature() throws Exception {
        assertFeatures(link(false), false);
    }

    @Test public void officialDeviceInfoStillEnablesResolutionFeature() throws Exception {
        assertFeatures(link(true), true);
    }

    @Test public void repeatedPreferenceDoesNotDuplicateFeatures() throws Exception {
        CarLifeLink link = link(true);
        preferExactCanvas(link);
        preferExactCanvas(link);
        assertFeatures(link, true);
    }

    @Test public void reconnectAttemptRetainsTheCanvasPreference() throws Exception {
        CarLifeLink link = link(false);
        preferExactCanvas(link);
        Method abandon = CarLifeLink.class.getDeclaredMethod("abandonAttempt");
        abandon.setAccessible(true);
        abandon.invoke(link);
        assertFeatures(link, true);
    }

    @Test public void videoRequestAndHostAdjustedCanvasKeepTheirOriginalDimensions() throws Exception {
        CarLifeLink link = link(false);
        preferExactCanvas(link);
        ByteArrayOutputStream wire = captureCommands(link);
        field("aesAckSent").setBoolean(link, true);
        Method onCmd = CarLifeLink.class.getDeclaredMethod("onCmd", int.class, byte[].class);
        onCmd.setAccessible(true);
        onCmd.invoke(link, CarLifeLink.MSG_MD_ENCRYPT_READY, new byte[0]);
        byte[] request = commandBody(wire, CarLifeLink.MSG_VIDEO_INIT);
        assertEquals(1920, CarLifeLink.Proto.Reader.intField(request, 1, 0));
        assertEquals(848, CarLifeLink.Proto.Reader.intField(request, 2, 0));
        assertEquals(20, CarLifeLink.Proto.Reader.intField(request, 3, 0));

        wire.reset();
        onCmd.invoke(link, CarLifeLink.MSG_VIDEO_INIT_DONE, new CarLifeLink.Proto.Writer()
                .int32(1, 1920).int32(2, 1080).int32(3, 20).toByteArray());
        assertEquals(1920, link.getCanvasWidth());
        assertEquals(1080, link.getCanvasHeight());
        assertEquals(0, commandBody(wire, CarLifeLink.MSG_VIDEO_START).length);
        assertTrue(link.isVideoStarted());
    }

    private static CarLifeLink link(boolean officialDeviceInfo) {
        CarLifeLink link = new CarLifeLink(new CarLifeLink.Callback() {
            public void onState(String state) {}
            public void onVideoInit(int width, int height, int fps) {}
            public void onVideoFrame(byte[] data, long timestampSec) {}
            public void onClosed(String reason) {}
        }, 1920, 848, 20);
        link.configureHost(officialDeviceInfo ? 1 : 0, officialDeviceInfo, officialDeviceInfo);
        return link;
    }

    private static void preferExactCanvas(CarLifeLink link) throws Exception {
        // Reflection lets the regression run against the pre-port version as well.
        Method preference = null;
        for (Method method : CarLifeLink.class.getMethods()) {
            if (method.getName().equals("preferExactCanvas") && method.getParameterCount() == 0) {
                preference = method;
            }
        }
        assertNotNull("Missing independent CarLife exact-canvas capability", preference);
        preference.invoke(link);
    }

    private static void assertFeatures(CarLifeLink link, boolean exact) throws Exception {
        ByteArrayOutputStream wire = captureCommands(link);
        Method ask = CarLifeLink.class.getDeclaredMethod("askContentEncryption");
        ask.setAccessible(true);
        ask.invoke(link);
        byte[] body = commandBody(wire, CarLifeLink.MSG_FEATURES);
        int count = exact ? 2 : 1;
        assertEquals(count, CarLifeLink.Proto.Reader.intField(body, 1, 0));
        List<Object> features = CarLifeLink.Proto.Reader.all(body).get(2);
        assertEquals(count, features.size());
        assertFeature((byte[]) features.get(0), "CONTENT_ENCRYPTION");
        if (exact) assertFeature((byte[]) features.get(1), "DISABLE_RESOLUTION_OPTION");
    }

    private static void assertFeature(byte[] feature, String name) {
        assertEquals(name, CarLifeLink.Proto.Reader.strField(feature, 1));
        assertEquals(1, CarLifeLink.Proto.Reader.intField(feature, 2, 0));
    }

    private static ByteArrayOutputStream captureCommands(CarLifeLink link) throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        Socket socket = new Socket() {
            @Override public boolean isConnected() { return true; }
            @Override public OutputStream getOutputStream() { return wire; }
        };
        @SuppressWarnings("unchecked")
        Map<CarLifeLink.Channel, Socket> sockets =
                (Map<CarLifeLink.Channel, Socket>) field("sockets").get(link);
        sockets.put(CarLifeLink.Channel.CMD, socket);
        return wire;
    }

    private static byte[] commandBody(ByteArrayOutputStream wire, int expectedMessage) throws Exception {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(wire.toByteArray()));
        int length = input.readUnsignedShort();
        assertEquals(0, input.readUnsignedShort());
        assertEquals(expectedMessage, input.readInt());
        byte[] body = new byte[length];
        input.readFully(body);
        assertEquals("Expected exactly one command", -1, input.read());
        return body;
    }

    private static Field field(String name) throws Exception {
        Field field = CarLifeLink.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }
}
