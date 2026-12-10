import os
import sys
import re
import subprocess

LWJGL_JAR = sys.argv[1]
OUT_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "ss-server", "src-lwjgl")

AUTO_STUB_CLASSES = [
    ("org.lwjgl.opengl.GL11", None, True),
    ("org.lwjgl.opengl.GL14", None, True),
    ("org.lwjgl.opengl.EXTFramebufferObject", None, True),
    ("org.lwjgl.opengl.ARBBufferObject", None, False),
    ("org.lwjgl.opengl.ARBVertexBufferObject", "org.lwjgl.opengl.ARBBufferObject", True),
    ("org.lwjgl.openal.AL", None, True),
    ("org.lwjgl.openal.AL10", None, True),
    ("org.lwjgl.openal.ALC10", None, True),
    ("org.lwjgl.openal.EFX10", None, True),
    ("org.lwjgl.input.Keyboard", None, False),
    ("org.lwjgl.input.Mouse", None, False),
]

def javap_constants(cls):
    return subprocess.check_output(
        ["javap", "-cp", LWJGL_JAR, "-constants", cls],
        text=True, errors="replace"
    )

def default_return(cls, ret_type, method_name, params_str):
    ret_type = ret_type.strip()
    if cls.endswith(".Keyboard"):
        if method_name == "isCreated":
            return "return true;"
        if method_name == "getKeyName":
            return 'return "KEY_" + p0;'
    if cls.endswith(".Mouse"):
        if method_name == "isCreated":
            return "return true;"
        if method_name == "getButtonCount":
            return "return 3;"
        if method_name == "hasWheel":
            return "return true;"
    if ret_type == "void":
        if method_name in ("glGenTextures", "glGenFramebuffersEXT", "glGenRenderbuffersEXT", "glGenBuffersARB") and "IntBuffer" in params_str:
            return "if (p0 != null) { for (int i = p0.position(); i < p0.limit(); i++) p0.put(i, nextId()); }"
        if method_name == "glGetInteger" and "IntBuffer" in params_str:
            return "if (p1 != null && p1.hasRemaining()) { int v = (p0 == 3379) ? 4096 : (p0 == 36183 ? 0 : 1); p1.put(p1.position(), v); }"
        return ""
    if ret_type == "boolean":
        return "return false;"
    if ret_type in ("int", "long", "short", "byte", "char"):
        if method_name in ("glGenTextures", "glGenFramebuffersEXT", "glGenRenderbuffersEXT", "glGenBuffersARB", "glGenLists"):
            return "return nextId();"
        if method_name == "glGetInteger":
            return "return (p0 == 3379) ? 4096 : 0;"
        if method_name == "glCheckFramebufferStatusEXT":
            return "return 36053;"
        if method_name == "glGetError":
            return "return 0;"
        return "return 0;"
    if ret_type in ("float", "double"):
        return "return 0;"
    if ret_type == "java.lang.String":
        return 'return "HeadlessGL";'
    return "return null;"

def parse_and_generate(cls, super_cls, is_final):
    raw = javap_constants(cls)
    pkg, simple = cls.rsplit(".", 1)
    lines = raw.splitlines()
    fields = []
    methods = []
    seen_sigs = set()

    for line in lines:
        s = line.strip()
        if not s or s.startswith("Compiled from") or s.startswith("public class ") or s.startswith("public final class ") or s == "}" or s.startswith("static {"):
            continue
        if "(" not in s:
            if not s.startswith("public "):
                continue
            if " = " in s:
                if " float " in s and not s.rstrip(";").endswith("f"):
                    s = s[:-1] + "f;"
                if " long " in s and not s.rstrip(";").endswith("L"):
                    s = s[:-1] + "L;"
                fields.append("    " + s)
            else:
                if "final int " in s:
                    fields.append("    " + s[:-1] + " = 0;")
                else:
                    fields.append("    " + s)
        else:
            if not s.startswith("public "):
                continue
            sig = s[:-1].strip()
            throws_part = ""
            if " throws " in sig:
                sig, throws_part = sig.split(" throws ", 1)
                throws_part = " throws " + throws_part
            m = re.match(r"^(public\s+(?:static\s+)?(?:final\s+)?(?:synchronized\s+)?)(.+?)\s+(\w+)\((.*)\)$", sig)
            if not m:
                continue
            mods, ret_type, name, params_raw = m.groups()
            params_list = [p.strip() for p in params_raw.split(",") if p.strip()]
            key = (name, tuple(params_list))
            if key in seen_sigs:
                continue
            seen_sigs.add(key)
            named_params = ", ".join(f"{pt} p{i}" for i, pt in enumerate(params_list))
            body = default_return(cls, ret_type, name, params_raw)
            methods.append(f"    {mods}{ret_type} {name}({named_params}){throws_part} {{ {body} }}")

    out_path = os.path.join(OUT_DIR, *pkg.split("."), simple + ".java")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    final_kw = "final " if is_final else ""
    ext_kw = f" extends {super_cls}" if super_cls else ""
    with open(out_path, "w", encoding="utf-8") as f:
        f.write(f"package {pkg};\n\n")
        f.write(f"public {final_kw}class {simple}{ext_kw} {{\n")
        f.write("    private static final java.util.concurrent.atomic.AtomicInteger ID_GEN = new java.util.concurrent.atomic.AtomicInteger(1);\n")
        f.write("    protected static int nextId() { return ID_GEN.getAndIncrement(); }\n\n")
        for fld in fields:
            f.write(fld + "\n")
        f.write("\n")
        for mth in methods:
            f.write(mth + "\n")
        f.write("}\n")
    print(f"Generated {cls} ({len(fields)} fields, {len(methods)} methods)")

def generate_context_capabilities():
    raw = javap_constants("org.lwjgl.opengl.ContextCapabilities")
    fields = []
    for line in raw.splitlines():
        s = line.strip()
        if s.startswith("public final boolean ") or s.startswith("public boolean "):
            name = s.rstrip(";").split()[-1]
            val = "true" if name in (
                "OpenGL11", "OpenGL12", "OpenGL13", "OpenGL14", "OpenGL15", "OpenGL20", "OpenGL21",
                "GL_EXT_framebuffer_object", "GL_ARB_vertex_buffer_object", "GL_ARB_texture_non_power_of_two",
                "GL_EXT_blend_func_separate", "GL_ARB_multisample"
            ) else "false"
            fields.append(f"    public final boolean {name} = {val};")
    out_path = os.path.join(OUT_DIR, "org", "lwjgl", "opengl", "ContextCapabilities.java")
    os.makedirs(os.path.dirname(out_path), exist_ok=True)
    with open(out_path, "w", encoding="utf-8") as f:
        f.write("package org.lwjgl.opengl;\n\npublic class ContextCapabilities {\n")
        for fld in fields:
            f.write(fld + "\n")
        f.write("    public ContextCapabilities() {}\n")
        f.write("}\n")
    print(f"Generated ContextCapabilities ({len(fields)} flags)")

def write_custom_shims():
    files = {
        ("org", "lwjgl", "opengl", "GLContext.java"): """package org.lwjgl.opengl;
import org.lwjgl.LWJGLException;
public final class GLContext {
    private static final ContextCapabilities CAPS = new ContextCapabilities();
    public GLContext() {}
    public static ContextCapabilities getCapabilities() { return CAPS; }
    static ContextCapabilities getCapabilities(Object context) { return CAPS; }
    static void setCapabilities(ContextCapabilities capabilities) {}
    public static synchronized void useContext(Object context) throws LWJGLException {}
    public static synchronized void useContext(Object context, boolean forwardCompatible) throws LWJGLException {}
    public static synchronized void loadOpenGLLibrary() throws LWJGLException {}
    public static synchronized void unloadOpenGLLibrary() {}
}
""",
        ("org", "lwjgl", "opengl", "Display.java"): """package org.lwjgl.opengl;
import java.awt.Canvas;
import java.nio.ByteBuffer;
import org.lwjgl.LWJGLException;
public final class Display {
    private static DisplayMode mode = new DisplayMode(1024, 768);
    private static boolean created = false;
    private static boolean fullscreen = false;
    private static String title = "Starsector Server (Headless)";
    public static Drawable getDrawable() { return null; }
    public static DisplayMode[] getAvailableDisplayModes() throws LWJGLException { return new DisplayMode[]{ mode }; }
    public static DisplayMode getDesktopDisplayMode() { return mode; }
    public static DisplayMode getDisplayMode() { return mode; }
    public static void setDisplayMode(DisplayMode m) throws LWJGLException { if (m != null) mode = m; }
    public static void setDisplayConfiguration(float gamma, float brightness, float contrast) throws LWJGLException {}
    public static void sync(int fps) {}
    public static String getTitle() { return title; }
    public static Canvas getParent() { return null; }
    public static void setParent(Canvas parent) throws LWJGLException {}
    public static void setFullscreen(boolean fs) throws LWJGLException { fullscreen = fs; }
    public static void setDisplayModeAndFullscreen(DisplayMode m) throws LWJGLException { if (m != null) mode = m; }
    public static boolean isFullscreen() { return fullscreen; }
    public static void setTitle(String newTitle) { title = newTitle; }
    public static boolean isCloseRequested() { return false; }
    public static boolean isVisible() { return false; }
    public static boolean isActive() { return true; }
    public static boolean isDirty() { return false; }
    public static void processMessages() {}
    public static void swapBuffers() throws LWJGLException {}
    public static void update() {}
    public static void update(boolean processMessages) {}
    public static void releaseContext() throws LWJGLException {}
    public static boolean isCurrent() throws LWJGLException { return created; }
    public static void makeCurrent() throws LWJGLException {}
    public static void create() throws LWJGLException { created = true; }
    public static void create(PixelFormat pf) throws LWJGLException { created = true; }
    public static void create(PixelFormat pf, Drawable shared) throws LWJGLException { created = true; }
    public static void create(PixelFormat pf, ContextAttribs attribs) throws LWJGLException { created = true; }
    public static void create(PixelFormat pf, Drawable shared, ContextAttribs attribs) throws LWJGLException { created = true; }
    public static void create(PixelFormatLWJGL pf) throws LWJGLException { created = true; }
    public static void create(PixelFormatLWJGL pf, Drawable shared) throws LWJGLException { created = true; }
    public static void setInitialBackground(float r, float g, float b) {}
    public static void destroy() { created = false; }
    public static boolean isCreated() { return created; }
    public static void setSwapInterval(int value) {}
    public static void setVSyncEnabled(boolean sync) {}
    public static void setLocation(int x, int y) {}
    public static String getAdapter() { return "HeadlessServer"; }
    public static String getVersion() { return "1.0"; }
    public static int setIcon(ByteBuffer[] icons) { return 0; }
    public static void setResizable(boolean resizable) {}
    public static boolean isResizable() { return false; }
    public static boolean wasResized() { return false; }
    public static int getX() { return 0; }
    public static int getY() { return 0; }
    public static int getWidth() { return mode.getWidth(); }
    public static int getHeight() { return mode.getHeight(); }
    public static float getPixelScaleFactor() { return 1.0f; }
}
""",
        ("org", "lwjgl", "Sys.java"): """package org.lwjgl;
public final class Sys {
    private static final long START_NANOS = System.nanoTime();
    public static String getVersion() { return "2.9.3-headless"; }
    public static void initialize() {}
    public static boolean is64Bit() { return true; }
    public static long getTimerResolution() { return 1000L; }
    public static long getTime() { return (System.nanoTime() - START_NANOS) / 1_000_000L; }
    public static void alert(String title, String message) {
        System.err.println("[SS-SERVER ALERT] " + title + ": " + message);
    }
    public static boolean openURL(String url) { return false; }
    public static String getClipboard() { return ""; }
}
""",
        ("org", "lwjgl", "input", "Cursor.java"): """package org.lwjgl.input;
import java.nio.IntBuffer;
import org.lwjgl.LWJGLException;
public class Cursor {
    public static final int CURSOR_ONE_BIT_TRANSPARENCY = 1;
    public static final int CURSOR_8_BIT_ALPHA = 2;
    public static final int CURSOR_ANIMATION = 4;
    public Cursor(int width, int height, int xHotspot, int yHotspot, int numImages, IntBuffer images, IntBuffer delays) throws LWJGLException {}
    public static int getMinCursorSize() { return 16; }
    public static int getMaxCursorSize() { return 64; }
    public static int getCapabilities() { return CURSOR_8_BIT_ALPHA; }
    Object getHandle() { return null; }
    public void destroy() {}
    protected void setTimeout() {}
    protected boolean hasTimedOut() { return false; }
    protected void nextCursor() {}
}
""",
        ("org", "lwjgl", "opengl", "Pbuffer.java"): """package org.lwjgl.opengl;
import org.lwjgl.LWJGLException;
import org.lwjgl.PointerBuffer;
public final class Pbuffer implements Drawable {
    public static final int PBUFFER_SUPPORTED = 1;
    public static final int RENDER_TEXTURE_SUPPORTED = 2;
    public static final int RENDER_TEXTURE_RECTANGLE_SUPPORTED = 4;
    public static final int RENDER_DEPTH_TEXTURE_SUPPORTED = 8;
    public static final int MIPMAP_LEVEL = 8315;
    public static final int CUBE_MAP_FACE = 8316;
    public static final int TEXTURE_CUBE_MAP_POSITIVE_X = 8317;
    public static final int TEXTURE_CUBE_MAP_NEGATIVE_X = 8318;
    public static final int TEXTURE_CUBE_MAP_POSITIVE_Y = 8319;
    public static final int TEXTURE_CUBE_MAP_NEGATIVE_Y = 8320;
    public static final int TEXTURE_CUBE_MAP_POSITIVE_Z = 8321;
    public static final int TEXTURE_CUBE_MAP_NEGATIVE_Z = 8322;
    public static final int FRONT_LEFT_BUFFER = 8323;
    public static final int FRONT_RIGHT_BUFFER = 8324;
    public static final int BACK_LEFT_BUFFER = 8325;
    public static final int BACK_RIGHT_BUFFER = 8326;
    public static final int DEPTH_BUFFER = 8327;
    private final int width, height;
    public Pbuffer(int w, int h, PixelFormat pf, Drawable shared) throws LWJGLException { this.width = w; this.height = h; }
    public Pbuffer(int w, int h, PixelFormat pf, RenderTexture rt, Drawable shared) throws LWJGLException { this.width = w; this.height = h; }
    public Pbuffer(int w, int h, PixelFormat pf, RenderTexture rt, Drawable shared, ContextAttribs attribs) throws LWJGLException { this.width = w; this.height = h; }
    public synchronized boolean isBufferLost() { return false; }
    public static int getCapabilities() { return PBUFFER_SUPPORTED; }
    public synchronized void setAttrib(int attrib, int value) {}
    public synchronized void bindTexImage(int buffer) {}
    public synchronized void releaseTexImage(int buffer) {}
    public synchronized int getHeight() { return height; }
    public synchronized int getWidth() { return width; }
    public void setCLSharingProperties(PointerBuffer props) throws LWJGLException {}
    public void destroy() {}
    public void releaseContext() throws LWJGLException {}
    public void makeCurrent() throws LWJGLException {}
    public boolean isCurrent() throws LWJGLException { return true; }
}
""",
    }
    for parts, content in files.items():
        p = os.path.join(OUT_DIR, *parts)
        os.makedirs(os.path.dirname(p), exist_ok=True)
        with open(p, "w", encoding="utf-8") as f:
            f.write(content)
        print("Wrote custom shim:", "/".join(parts))

if __name__ == "__main__":
    for cls, super_cls, is_final in AUTO_STUB_CLASSES:
        parse_and_generate(cls, super_cls, is_final)
    generate_context_capabilities()
    write_custom_shims()
