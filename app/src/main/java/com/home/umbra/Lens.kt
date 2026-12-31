package com.home.umbra

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Draws each frame of the screen again with OpenGL: dark, but with the photos as they are. All calls belong on one thread. */
class Lens(private val width: Int, private val height: Int, output: Surface, private val side: Int) {
    private val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    private val context: android.opengl.EGLContext
    private val window: android.opengl.EGLSurface
    private val texture: Int
    private val across = Cells.across(width)
    private val down = Cells.down(height)
    private val buffer = ByteBuffer.allocateDirect(maxOf(Rows.COLUMNS * height, across * down, width * Tracker.ROWS) * 4).order(ByteOrder.nativeOrder())
    private val numbers = buffer.asIntBuffer()
    private val matrix = FloatArray(16)
    private val copy: Program
    private val cell: Program
    private val dark: Program
    private val photo: Program
    private val opening: Program
    private val mended: Program
    private val different: Program

    // The frame in small, to be read back
    private val rows: Target
    private val cells: Target
    private val coarse: Target
    private val kept by lazy { Target(width, height) }
    private val blocks by lazy { Target((width + BLOCK - 1) / BLOCK, (height + BLOCK - 1) / BLOCK) }
    private var keeps = false
    private var keptLook = 0
    private val columns: Array<Target> // This frame and the one before, in turns
    private var turn = 0

    val input: SurfaceTexture

    init {
        EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)
        val configs = arrayOfNulls<EGLConfig>(1)
        val wanted = intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_NONE)
        check(EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, IntArray(1), 0) && configs[0] != null) { "No EGL configuration" }
        fun context(vararg more: Int) = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, *more, EGL14.EGL_NONE), 0)
        // The open app keeps the graphics chip busy, and this has to be ready in time for the display
        val first = if ("EGL_IMG_context_priority" in EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS).orEmpty()) context(PRIORITY, PRIORITY_HIGH) else EGL14.EGL_NO_CONTEXT
        context = if (first != EGL14.EGL_NO_CONTEXT) first else context()
        window = EGL14.eglCreateWindowSurface(display, configs[0], output, intArrayOf(EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, window, window, context)) { "OpenGL did not start" }
        EGL14.eglSwapInterval(display, 0) // The frames come at the pace of the display, so there is nothing to wait for

        copy = Program("void main() { gl_FragColor = vec4(texture2D(screen, at).rgb, 1.); }")
        cell = Program(
            """
            uniform vec2 quarter;
            vec3 tap(vec2 d) { return texture2D(screen, at + d * quarter).rgb; }
            void main() {
                vec3 a = tap(vec2(-1., -1.)), b = tap(vec2(1., -1.)), c = tap(vec2(-1., 1.)), d = tap(vec2(1., 1.));
                vec3 range = max(max(a, b), max(c, d)) - min(min(a, b), min(c, d));
                gl_FragColor = vec4((a + b + c + d) / 4., max(range.r, max(range.g, range.b)));
            }
            """
        )
        // The same colour with the opposite lightness: white becomes #121212 and blue stays blue
        val darken = "vec3 darken(vec3 c) { return .07 + .87 * (c + 1. - max(c.r, max(c.g, c.b)) - min(c.r, min(c.g, c.b))); }"
        dark = Program("$darken void main() { gl_FragColor = vec4(darken(texture2D(screen, at).rgb), 1.); }")
        // Only what is light and has no colour, such as an empty window that opens over the home screen
        opening = Program(
            """
            uniform vec3 plain; // The colour of the start screen, or black if there is none yet
            $darken
            void main() {
                vec3 c = texture2D(screen, at).rgb;
                float high = max(plain.r, max(plain.g, plain.b));
                float low = min(c.r, min(c.g, c.b));
                vec3 off = abs(c - plain);
                float drawn = min(1., 1.6 * max(off.r, max(off.g, off.b)));
                // On a start screen in the colour of the brand, that colour changes places with the background
                gl_FragColor = vec4(high > 0. ? .07 + .85 * drawn * plain / high : mix(c, darken(c), smoothstep(.75, .9, low)), 1.);
            }
            """
        )
        photo = Program(
            """
            uniform vec4 box; // Centre and half size
            uniform vec3 around;
            uniform float radius, band;
            $darken
            void main() {
                vec3 c = texture2D(screen, at).rgb;
                vec2 q = abs(point - box.xy) - box.zw + radius;
                float inside = radius - length(max(q, 0.)) - min(max(q.x, q.y), 0.); // Distance to the rounded edge
                vec3 off = abs(c - around);
                float photo = smoothstep(.02, .25, max(off.r, max(off.g, off.b)));
                gl_FragColor = vec4(inside > band ? c : mix(darken(c), c, photo), 1.);
            }
            """
        )

        // The system leaves a white that something was multiplied with at a few steps of brightness. They are spread out again
        mended = Program(
            """
            uniform vec2 pixel;
            uniform vec4 box; // Centre and half size
            uniform float white, page, radius;
            float high(vec3 c) { return max(c.r, max(c.g, c.b)); }
            float near(vec2 d) { return high(texture2D(screen, at + d * pixel).rgb); }
            void main() {
                vec3 c = texture2D(screen, at).rgb;
                float here = high(c), limit = white + .01;
                vec3 found;
                // At the edges and corners of a tile that is lighter than the page, the pixels tell which of the two they are
                vec2 q = max(abs(point - box.xy) - box.zw + radius, 0.);
                if (page >= 0. && here <= limit && radius - length(q) < ${Mend.NEAR}.) found = mix(c, vec3($PAPER), clamp((here - page) / (white - page), 0., 1.));
                else if (here <= limit) found = min(c * $PAPER / white, 1.);
                else {
                    // Half of a pixel at the edge of something light can be the white that is dark now
                    float least = min(min(near(vec2(-1., 0.)), near(vec2(1., 0.))), min(near(vec2(0., -1.)), near(vec2(0., 1.))));
                    float most = max(max(near(vec2(-1., 0.)), near(vec2(1., 0.))), max(near(vec2(0., -1.)), near(vec2(0., 1.))));
                    float part = least <= limit ? clamp((max(most, here) - here) / max(most - white, .01), 0., 1.) : 0.;
                    found = min(c + part * ($PAPER - white), 1.);
                }
                gl_FragColor = vec4(found, 1.);
            }
            """
        )

        // Whether any pixel is not as it was
        different = Program(
            """
            uniform sampler2D before;
            uniform vec2 right, below, block; // One step on the screen, and the size of what a pixel stands for
            void main() {
                float most = 0.;
                for (int y = 0; y < $BLOCK; y++) for (int x = 0; x < $BLOCK; x++) {
                    vec2 d = (vec2(float(x), float(y)) + .5) / $BLOCK. - .5;
                    vec3 off = abs(texture2D(screen, at + d.x * right + d.y * below).rgb - texture2D(before, point / size + d * block).rgb);
                    most = max(most, max(off.r, max(off.g, off.b)));
                }
                gl_FragColor = vec4(most > .002 ? 1. : 0.);
            }
            """
        )

        rows = Target(Rows.COLUMNS, height)
        cells = Target(across, down)
        coarse = Target(width / side, height / side)
        columns = arrayOf(Target(width, Tracker.ROWS), Target(width, Tracker.ROWS))
        texture = IntArray(1).also { GLES20.glGenTextures(1, it, 0) }[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        for (side in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, side, GLES20.GL_CLAMP_TO_EDGE)
        for (filter in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, filter, GLES20.GL_NEAREST)
        input = SurfaceTexture(texture).apply { setDefaultBufferSize(width, height) }
    }

    /** A look at the frame that was taken. */
    fun next(): Rows {
        turn = 1 - turn
        rows.draw(copy)
        columns[turn].draw(copy)
        return Rows(width, height, rows.read())
    }

    /** Takes the newest frame, and leaves out the ones that came too fast. Returns whether there is one. */
    fun take(): Boolean {
        val last = input.timestamp
        drain()
        if (input.timestamp == last) return false
        input.getTransformMatrix(matrix)
        return true
    }

    /** Remembers the frame that was taken last for [isSame], or forgets it. [look] is what it looks like in small. */
    fun keep(yes: Boolean, look: IntArray? = null) {
        keeps = yes
        if (!yes) return
        kept.draw(copy)
        keptLook = look.contentHashCode()
    }

    /**
     * Whether the frame is the one that was kept, to the pixel. Some displays send everything once more when nothing has
     * happened for a moment. Drawing that would make them do so again, without an end.
     */
    fun isSame(look: IntArray): Boolean {
        if (!keeps || look.contentHashCode() != keptLook) return false // The rest takes some time
        blocks.draw(different) { at ->
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, kept.texture)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glUniform1i(at("before"), 1)
            GLES20.glUniform2f(at("right"), matrix[0] / blocks.w, matrix[1] / blocks.w)
            GLES20.glUniform2f(at("below"), -matrix[4] / blocks.h, -matrix[5] / blocks.h)
            GLES20.glUniform2f(at("block"), 1f / blocks.w, 1f / blocks.h)
        }
        return blocks.read(again = true).all { it == 0 }
    }

    /** Frames that are not taken block the ones after them. */
    fun drain() {
        do {
            val newest = input.timestamp
            input.updateTexImage()
        } while (input.timestamp != newest)
    }

    /** [Tracker.ROWS] samples of every column. */
    fun columns(previous: Boolean) = columns[if (previous) 1 - turn else turn].read()

    fun cells() = Cells(width, height, small(cells).read())

    /** The same for [Mend], in larger ones. The result is only valid until the next call, as its memory is used again. */
    fun coarseCells() = Cells(width, height, small(coarse).read(again = true), side)

    private fun small(into: Target) = into.apply { draw(cell) { GLES20.glUniform2f(it("quarter"), .25f / w, .25f / h) } }

    /** A small picture, with the top row of the screen first in memory. */
    private inner class Target(val w: Int, val h: Int) {
        private val frame = IntArray(1)
        val texture: Int
        private val passing by lazy { IntArray(w * h) }

        init {
            val name = IntArray(1)
            GLES20.glGenTextures(1, name, 0)
            texture = name[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
            for (filter in intArrayOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, filter, GLES20.GL_NEAREST)
            for (side in intArrayOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, side, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glGenFramebuffers(1, frame, 0)
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frame[0])
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, texture, 0)
            check(GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE) { "No framebuffer" }
        }

        fun draw(program: Program, uniforms: ((String) -> Int) -> Unit = {}) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frame[0])
            GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
            GLES20.glViewport(0, 0, w, h)
            program.draw(up = false, uniforms)
        }

        fun read(again: Boolean = false): IntArray {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, frame[0])
            buffer.clear()
            GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buffer)
            return (if (again) passing else IntArray(w * h)).also { numbers.position(0); numbers.get(it) }
        }
    }

    /** For an app that is still opening. [plain] is the colour of its start screen. */
    fun showOpening(plain: Int?) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        opening.draw { at -> (plain ?: 0).let { GLES20.glUniform3f(at("plain"), (it and 255) / 255f, (it shr 8 and 255) / 255f, (it shr 16 and 255) / 255f) } }
        EGL14.eglSwapBuffers(display, window)
    }

    /** Shows the frame that [next] took last. Everything outside [body] stays as it is, and so do the [photos] where they are inside [area]. */
    fun show(body: Box, area: Box, photos: List<Tracker.Photo>, keyboard: Box?, radius: Float) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        if (body.area < width * height) copy.draw()
        if (!body.isEmpty) {
            GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
            scissor(body)
            dark.draw()
            val visible = body.and(area)
            for (p in photos) {
                val b = p.box
                val clip = b.and(visible)
                if (clip.isEmpty) continue
                scissor(clip)
                photo.draw { at ->
                    GLES20.glUniform4f(at("box"), (b.left + b.right) / 2f, (b.top + b.bottom) / 2f, b.width / 2f, b.height / 2f)
                    GLES20.glUniform3f(at("around"), (p.around and 255) / 255f, (p.around shr 8 and 255) / 255f, (p.around shr 16 and 255) / 255f)
                    GLES20.glUniform1f(at("radius"), minOf(radius, b.width / 2f, b.height / 2f))
                    GLES20.glUniform1f(at("band"), if (p.exact) 1.5f else Cells.CELL * 2.5f)
                }
            }
            keyboard?.and(body)?.takeUnless(Box::isEmpty)?.let { scissor(it); copy.draw() }
        }
        EGL14.eglSwapBuffers(display, window)
    }

    /** Shows the frame as it is, so that nobody sees this layer come and go, and brings back what was found to be hidden in it. */
    fun showMended(spots: List<Mend.Spot>, radius: Float) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, width, height)
        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        copy.draw()
        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)
        for (spot in spots) {
            val b = spot.box
            scissor(b)
            mended.draw { at ->
                GLES20.glUniform2f(at("pixel"), 1f / width, 1f / height)
                GLES20.glUniform4f(at("box"), (b.left + b.right) / 2f, (b.top + b.bottom) / 2f, b.width / 2f, b.height / 2f)
                GLES20.glUniform1f(at("white"), spot.white / 255f)
                GLES20.glUniform1f(at("page"), spot.page / 255f)
                GLES20.glUniform1f(at("radius"), minOf(radius, b.width / 2f, b.height / 2f))
            }
        }
        EGL14.eglSwapBuffers(display, window)
    }

    private fun scissor(b: Box) = GLES20.glScissor(b.left, height - b.bottom, b.width, b.height)

    fun close() {
        input.release()
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, window)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
    }

    private inner class Program(fragment: String) {
        private val id = GLES20.glCreateProgram()
        private val places = HashMap<String, Int>()
        private val corner: Int

        init {
            attach(GLES20.GL_VERTEX_SHADER, """
                attribute vec2 corner; uniform mat4 matrix; uniform highp vec2 size; uniform float up; varying vec2 at; varying vec2 point;
                void main() {
                    at = (matrix * vec4(corner.x, 1. - corner.y, 0., 1.)).xy;
                    point = corner * size;
                    gl_Position = vec4(corner.x * 2. - 1., (corner.y * 2. - 1.) * up, 0., 1.);
                }""")
            attach(GLES20.GL_FRAGMENT_SHADER, "#extension GL_OES_EGL_image_external : require\nprecision highp float; uniform samplerExternalOES screen; uniform vec2 size; varying vec2 at; varying vec2 point;\n$fragment")
            GLES20.glLinkProgram(id)
            val ok = IntArray(1).also { GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, it, 0) }
            check(ok[0] != 0) { GLES20.glGetProgramInfoLog(id) }
            corner = GLES20.glGetAttribLocation(id, "corner")
        }

        private fun attach(type: Int, source: String) {
            val shader = GLES20.glCreateShader(type)
            GLES20.glShaderSource(shader, source)
            GLES20.glCompileShader(shader)
            val ok = IntArray(1).also { GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, it, 0) }
            check(ok[0] != 0) { GLES20.glGetShaderInfoLog(shader) }
            GLES20.glAttachShader(id, shader)
        }

        /** @param up false to have the top row of the screen first in memory */
        fun draw(up: Boolean = true, uniforms: ((String) -> Int) -> Unit = {}) {
            GLES20.glUseProgram(id)
            val place = { name: String -> places.getOrPut(name) { GLES20.glGetUniformLocation(id, name) } }
            GLES20.glUniformMatrix4fv(place("matrix"), 1, false, matrix, 0)
            GLES20.glUniform2f(place("size"), width.toFloat(), height.toFloat())
            GLES20.glUniform1f(place("up"), if (up) -1f else 1f)
            uniforms(place)
            GLES20.glEnableVertexAttribArray(corner)
            GLES20.glVertexAttribPointer(corner, 2, GLES20.GL_FLOAT, false, 0, CORNERS.position(0))
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        }
    }

    private companion object {
        const val BLOCK = 16
        const val PAPER = .92 // White is not quite as bright as it could be
        const val PRIORITY = 0x3100
        const val PRIORITY_HIGH = 0x3101
        val CORNERS: java.nio.Buffer = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f))
    }
}
