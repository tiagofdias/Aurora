//! Small OpenGL helpers shared by the video engines.
//!
//! The video engines draw into an off-screen texture that Slint then composites
//! like any other image. Engines are free to change GL state, so every engine
//! call is wrapped in a [`StateGuard`] that puts back what Slint's renderer
//! relies on.

use glow::HasContext;
use std::num::NonZeroU32;
use std::rc::Rc;

/// Saves the bits of GL state that video renderers commonly touch and restores
/// them on drop.
pub struct StateGuard<'a> {
    gl: &'a glow::Context,
    draw_fbo: Option<glow::Framebuffer>,
    read_fbo: Option<glow::Framebuffer>,
    viewport: [i32; 4],
    scissor_box: [i32; 4],
    program: Option<glow::Program>,
    vao: Option<glow::VertexArray>,
    array_buffer: Option<glow::Buffer>,
    active_texture: i32,
    texture0: Option<glow::Texture>,
    blend: bool,
    blend_src_rgb: i32,
    blend_dst_rgb: i32,
    blend_src_a: i32,
    blend_dst_a: i32,
    scissor: bool,
    depth: bool,
    stencil: bool,
    cull: bool,
    unpack_alignment: i32,
    pack_alignment: i32,
    unpack_row_length: i32,
    unpack_skip_rows: i32,
    unpack_skip_pixels: i32,
    unpack_buffer: Option<glow::Buffer>,
    color_mask: [bool; 4],
}

impl<'a> StateGuard<'a> {
    /// Puts the state the engines assume (GL defaults) in place. Slint's
    /// renderer leaves stencil, masks and pixel-store settings of its own.
    pub fn reset_for_engine(&self) {
        let gl = self.gl;
        unsafe {
            gl.disable(glow::SCISSOR_TEST);
            gl.disable(glow::STENCIL_TEST);
            gl.disable(glow::DEPTH_TEST);
            gl.disable(glow::CULL_FACE);
            gl.disable(glow::BLEND);
            gl.color_mask(true, true, true, true);
            gl.bind_buffer(glow::PIXEL_UNPACK_BUFFER, None);
            gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, 4);
            gl.pixel_store_i32(glow::UNPACK_ROW_LENGTH, 0);
            gl.pixel_store_i32(glow::UNPACK_SKIP_ROWS, 0);
            gl.pixel_store_i32(glow::UNPACK_SKIP_PIXELS, 0);
            gl.pixel_store_i32(glow::PACK_ALIGNMENT, 4);
            gl.active_texture(glow::TEXTURE0);
            gl.use_program(None);
        }
    }

    /// # Safety
    /// A GL context must be current on this thread.
    pub unsafe fn new(gl: &'a glow::Context) -> Self {
        unsafe {
            let mut viewport = [0; 4];
            gl.get_parameter_i32_slice(glow::VIEWPORT, &mut viewport);
            let mut scissor_box = [0; 4];
            gl.get_parameter_i32_slice(glow::SCISSOR_BOX, &mut scissor_box);
            let active_texture = gl.get_parameter_i32(glow::ACTIVE_TEXTURE);
            gl.active_texture(glow::TEXTURE0);
            let texture0 = gl.get_parameter_texture(glow::TEXTURE_BINDING_2D);
            Self {
                gl,
                draw_fbo: gl.get_parameter_framebuffer(glow::DRAW_FRAMEBUFFER_BINDING),
                read_fbo: gl.get_parameter_framebuffer(glow::READ_FRAMEBUFFER_BINDING),
                viewport,
                scissor_box,
                program: gl.get_parameter_program(glow::CURRENT_PROGRAM),
                vao: gl.get_parameter_vertex_array(glow::VERTEX_ARRAY_BINDING),
                array_buffer: gl.get_parameter_buffer(glow::ARRAY_BUFFER_BINDING),
                active_texture,
                texture0,
                blend: gl.is_enabled(glow::BLEND),
                blend_src_rgb: gl.get_parameter_i32(glow::BLEND_SRC_RGB),
                blend_dst_rgb: gl.get_parameter_i32(glow::BLEND_DST_RGB),
                blend_src_a: gl.get_parameter_i32(glow::BLEND_SRC_ALPHA),
                blend_dst_a: gl.get_parameter_i32(glow::BLEND_DST_ALPHA),
                scissor: gl.is_enabled(glow::SCISSOR_TEST),
                depth: gl.is_enabled(glow::DEPTH_TEST),
                stencil: gl.is_enabled(glow::STENCIL_TEST),
                cull: gl.is_enabled(glow::CULL_FACE),
                unpack_alignment: gl.get_parameter_i32(glow::UNPACK_ALIGNMENT),
                pack_alignment: gl.get_parameter_i32(glow::PACK_ALIGNMENT),
                unpack_row_length: gl.get_parameter_i32(glow::UNPACK_ROW_LENGTH),
                unpack_skip_rows: gl.get_parameter_i32(glow::UNPACK_SKIP_ROWS),
                unpack_skip_pixels: gl.get_parameter_i32(glow::UNPACK_SKIP_PIXELS),
                unpack_buffer: gl.get_parameter_buffer(glow::PIXEL_UNPACK_BUFFER_BINDING),
                color_mask: {
                    let mut m = [0i32; 4];
                    gl.get_parameter_i32_slice(glow::COLOR_WRITEMASK, &mut m);
                    [m[0] != 0, m[1] != 0, m[2] != 0, m[3] != 0]
                },
            }
        }
    }
}

fn set_cap(gl: &glow::Context, cap: u32, on: bool) {
    unsafe {
        if on {
            gl.enable(cap)
        } else {
            gl.disable(cap)
        }
    }
}

impl Drop for StateGuard<'_> {
    fn drop(&mut self) {
        let gl = self.gl;
        unsafe {
            gl.bind_framebuffer(glow::DRAW_FRAMEBUFFER, self.draw_fbo);
            gl.bind_framebuffer(glow::READ_FRAMEBUFFER, self.read_fbo);
            let [x, y, w, h] = self.viewport;
            gl.viewport(x, y, w, h);
            let [x, y, w, h] = self.scissor_box;
            gl.scissor(x, y, w, h);
            gl.use_program(self.program);
            gl.bind_vertex_array(self.vao);
            gl.bind_buffer(glow::ARRAY_BUFFER, self.array_buffer);
            gl.active_texture(glow::TEXTURE0);
            gl.bind_texture(glow::TEXTURE_2D, self.texture0);
            gl.active_texture(self.active_texture as u32);
            set_cap(gl, glow::BLEND, self.blend);
            gl.blend_func_separate(
                self.blend_src_rgb as u32,
                self.blend_dst_rgb as u32,
                self.blend_src_a as u32,
                self.blend_dst_a as u32,
            );
            set_cap(gl, glow::SCISSOR_TEST, self.scissor);
            set_cap(gl, glow::DEPTH_TEST, self.depth);
            set_cap(gl, glow::STENCIL_TEST, self.stencil);
            set_cap(gl, glow::CULL_FACE, self.cull);
            gl.pixel_store_i32(glow::UNPACK_ALIGNMENT, self.unpack_alignment);
            gl.pixel_store_i32(glow::PACK_ALIGNMENT, self.pack_alignment);
            gl.pixel_store_i32(glow::UNPACK_ROW_LENGTH, self.unpack_row_length);
            gl.pixel_store_i32(glow::UNPACK_SKIP_ROWS, self.unpack_skip_rows);
            gl.pixel_store_i32(glow::UNPACK_SKIP_PIXELS, self.unpack_skip_pixels);
            gl.bind_buffer(glow::PIXEL_UNPACK_BUFFER, self.unpack_buffer);
            let [r, g, b, a] = self.color_mask;
            gl.color_mask(r, g, b, a);
        }
    }
}

/// The texture bindings an engine left behind after drawing.
///
/// Slint's renderer binds its own images (icons, logos) between video draws.
/// Some engine paths (MDK with hardware decoding on Windows, for one) bind a
/// frame's texture once and redraw from that binding while the stream
/// stalls; without this they would sample whatever image Slint drew last.
#[derive(Default)]
pub struct EngineTextures {
    saved: Vec<(u32, u32, glow::Texture)>,
}

const UNITS: u32 = 8;
const TARGETS: [(u32, u32); 2] =
    [(glow::TEXTURE_2D, glow::TEXTURE_BINDING_2D), (glow::TEXTURE_RECTANGLE, glow::TEXTURE_BINDING_RECTANGLE)];

impl EngineTextures {
    /// Puts the engine's bindings back before it draws.
    ///
    /// # Safety
    /// A GL context must be current on this thread.
    pub unsafe fn restore(&self, gl: &glow::Context) {
        unsafe {
            // Nothing of Slint's may be left bound: a unit the engine never
            // bound itself must read as empty (black), not as the icon Slint
            // drew last. That is also what keeps `capture` from recording
            // Slint's images as the engine's.
            for unit in 0..UNITS {
                gl.active_texture(glow::TEXTURE0 + unit);
                for (target, _) in TARGETS {
                    gl.bind_texture(target, None);
                }
            }
            for &(unit, target, tex) in &self.saved {
                // Skip textures the engine has deleted since.
                if gl.is_texture(tex) {
                    gl.active_texture(glow::TEXTURE0 + unit);
                    gl.bind_texture(target, Some(tex));
                }
            }
            gl.active_texture(glow::TEXTURE0);
        }
    }

    /// Records the engine's bindings after it drew.
    ///
    /// # Safety
    /// A GL context must be current on this thread.
    pub unsafe fn capture(&mut self, gl: &glow::Context) {
        unsafe {
            let active = gl.get_parameter_i32(glow::ACTIVE_TEXTURE) as u32;
            self.saved.clear();
            for unit in 0..UNITS {
                gl.active_texture(glow::TEXTURE0 + unit);
                for (target, binding) in TARGETS {
                    if let Some(t) = gl.get_parameter_texture(binding) {
                        self.saved.push((unit, target, t));
                    }
                }
            }
            gl.active_texture(active);
        }
    }

    pub fn clear(&mut self) {
        self.saved.clear();
    }
}

/// An RGBA texture with a framebuffer attached, used as the video engine's
/// render target.
pub struct VideoTarget {
    gl: Rc<glow::Context>,
    pub texture: glow::Texture,
    pub fbo: glow::Framebuffer,
    pub width: u32,
    pub height: u32,
}

impl VideoTarget {
    /// # Safety
    /// A GL context must be current on this thread.
    pub unsafe fn new(gl: &Rc<glow::Context>, width: u32, height: u32) -> Option<Self> {
        unsafe {
            let _guard = StateGuard::new(gl);
            let texture = gl.create_texture().ok()?;
            gl.bind_texture(glow::TEXTURE_2D, Some(texture));
            gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MIN_FILTER, glow::LINEAR as i32);
            gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_MAG_FILTER, glow::LINEAR as i32);
            gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_WRAP_S, glow::CLAMP_TO_EDGE as i32);
            gl.tex_parameter_i32(glow::TEXTURE_2D, glow::TEXTURE_WRAP_T, glow::CLAMP_TO_EDGE as i32);
            gl.pixel_store_i32(glow::UNPACK_ROW_LENGTH, 0);
            gl.tex_image_2d(
                glow::TEXTURE_2D,
                0,
                glow::RGBA8 as i32,
                width as i32,
                height as i32,
                0,
                glow::RGBA,
                glow::UNSIGNED_BYTE,
                glow::PixelUnpackData::Slice(None),
            );
            let fbo = gl.create_framebuffer().ok()?;
            gl.bind_framebuffer(glow::FRAMEBUFFER, Some(fbo));
            gl.framebuffer_texture_2d(
                glow::FRAMEBUFFER,
                glow::COLOR_ATTACHMENT0,
                glow::TEXTURE_2D,
                Some(texture),
                0,
            );
            if gl.check_framebuffer_status(glow::FRAMEBUFFER) != glow::FRAMEBUFFER_COMPLETE {
                gl.delete_framebuffer(fbo);
                gl.delete_texture(texture);
                return None;
            }
            gl.viewport(0, 0, width as i32, height as i32);
            gl.clear_color(0.0, 0.0, 0.0, 1.0);
            gl.clear(glow::COLOR_BUFFER_BIT);
            Some(Self { gl: gl.clone(), texture, fbo, width, height })
        }
    }

    pub fn fbo_id(&self) -> u32 {
        self.fbo.0.get()
    }

    /// Wraps the texture as a Slint image. The image stays valid for as long as
    /// this target lives, and every frame drawn into the texture shows up
    /// without touching the image again.
    pub fn as_image(&self) -> slint::Image {
        let id: NonZeroU32 = self.texture.0;
        unsafe {
            slint::BorrowedOpenGLTextureBuilder::new_gl_2d_rgba_texture(
                id,
                (self.width, self.height).into(),
            )
            .origin(slint::BorrowedOpenGLTextureOrigin::BottomLeft)
            .build()
        }
    }
}

impl VideoTarget {
    /// Paints the target black, so a new channel never opens on the last
    /// picture of the previous one.
    ///
    /// # Safety
    /// A GL context must be current on this thread.
    pub unsafe fn clear(&self) {
        unsafe {
            let g = StateGuard::new(&self.gl);
            g.reset_for_engine();
            self.gl.bind_framebuffer(glow::FRAMEBUFFER, Some(self.fbo));
            self.gl.viewport(0, 0, self.width as i32, self.height as i32);
            self.gl.clear_color(0.0, 0.0, 0.0, 1.0);
            self.gl.clear(glow::COLOR_BUFFER_BIT);
        }
    }
}

impl Drop for VideoTarget {
    fn drop(&mut self) {
        unsafe {
            self.gl.delete_framebuffer(self.fbo);
            self.gl.delete_texture(self.texture);
        }
    }
}
