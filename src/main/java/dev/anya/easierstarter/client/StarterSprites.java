package dev.anya.easierstarter.client;

import com.cobblemon.mod.common.api.gui.GuiUtilsKt;
import com.cobblemon.mod.common.api.pokemon.PokemonSpecies;
import com.cobblemon.mod.common.client.render.SpriteType;
import com.cobblemon.mod.common.client.render.models.blockbench.FloatingState;
import com.cobblemon.mod.common.client.render.models.blockbench.repository.VaryingModelRepository;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.GlStateManager;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexSorting;
import dev.anya.easierstarter.EasierStarter;
import dev.anya.easierstarter.network.PickerState;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL13;
import org.lwjgl.opengl.GL14;
import org.lwjgl.opengl.GL30;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Small static pixels sourced exclusively from the player's installed Cobblemon assets.
 * Native sprite overrides are used where available; otherwise a form-aware portrait is
 * rasterized once on the render thread. The strip never animates a row of 3D models.
 */
@EventBusSubscriber(modid = EasierStarter.MOD_ID, bus = EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class StarterSprites implements AutoCloseable {
    private static final Logger LOGGER = LoggerFactory.getLogger("easierstarter/sprites");
    private static final int PIXELS = 48;
    private static final int LIMIT = 32;
    private static final AtomicLong TEXTURE_IDS = new AtomicLong();
    private static final Set<StarterSprites> INSTANCES = Collections.newSetFromMap(new WeakHashMap<>());
    private final Map<String, Sprite> cache = new LinkedHashMap<>(LIMIT, 0.75F, true);
    private boolean generatedThisFrame;
    private boolean closed;
    private int renderedCount;
    private int failureCount;
    private int invalidationCount;

    public StarterSprites() {
        INSTANCES.add(this);
    }

    @SubscribeEvent
    public static void registerReloadListener(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((ResourceManagerReloadListener) manager -> {
            // Resource reload application runs on the render executor. Do not leave an
            // old form image in the strip after a resource pack/model change.
            for (StarterSprites sprites : Set.copyOf(INSTANCES)) sprites.invalidate();
        });
    }

    /** Call once before drawing the strip. At most one new model is rasterized per frame. */
    public void beginFrame() {
        generatedThisFrame = false;
    }

    /** Returns false while a new image is queued or if its actual assets are unavailable. */
    public boolean render(GuiGraphics graphics, PickerState.EntryView view, int x, int y, int size) {
        if (closed || view == null || size <= 0) return false;
        Set<String> aspects = view.aspects() == null ? Set.of() : Set.copyOf(view.aspects());
        String key = view.speciesId() + "|" + view.formName() + "|" + String.join(",", new TreeSet<>(aspects));
        Sprite sprite = cache.get(key);
        if (sprite == null) {
            if (generatedThisFrame) return false;
            generatedThisFrame = true;
            try {
                ResourceLocation speciesId = ResourceLocation.parse(view.speciesId());
                FloatingState state = new FloatingState();
                state.setCurrentAspects(aspects);
                ResourceLocation nativeSprite = VaryingModelRepository.INSTANCE.getSprite(speciesId, state, SpriteType.PORTRAIT);
                if (nativeSprite != null && Minecraft.getInstance().getResourceManager().getResource(nativeSprite).isPresent()) {
                    sprite = new Sprite(nativeSprite, false);
                } else {
                    sprite = rasterize(graphics, speciesId, state);
                    renderedCount++;
                }
            } catch (RuntimeException exception) {
                failureCount++;
                LOGGER.warn("Cannot prepare starter sprite {} ({}, {})", view.id(), view.speciesId(), aspects, exception);
                // Cache a failed result too: a broken optional resource must not be
                // retried on every frame. A resource reload clears this entry.
                sprite = new Sprite(null, false);
            }
            cache.put(key, sprite);
            while (cache.size() > LIMIT) {
                String eldest = cache.keySet().iterator().next();
                release(cache.remove(eldest));
            }
        }
        if (sprite.location() == null) return false;
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.setShaderColor(1F, 1F, 1F, 1F);
        // The full texture is addressed with normalized UVs; this also accepts native
        // resource-pack sprite dimensions without making assumptions about their size.
        graphics.blit(sprite.location(), x, y, 0F, 0F, size, size, size, size);
        return true;
    }

    private Sprite rasterize(GuiGraphics graphics, ResourceLocation speciesId, FloatingState state) {
        Minecraft minecraft = Minecraft.getInstance();
        var species = PokemonSpecies.getByIdentifier(speciesId);
        if (species == null) throw new IllegalArgumentException("Unknown client species " + speciesId);
        // Flush the strip's pending vertices into its real target before switching FBOs.
        graphics.flush();
        SavedRenderState previous = new SavedRenderState();
        TextureTarget target = null;
        NativeImage image = null;
        DynamicTexture texture = null;
        RenderSystem.getModelViewStack().pushMatrix();
        try {
            RenderSystem.disableScissor();
            target = new TextureTarget(PIXELS, PIXELS, true, Minecraft.ON_OSX);
            target.setClearColor(0F, 0F, 0F, 0F);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);
            RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0F, PIXELS, PIXELS, 0F, -1000F, 1000F),
                    VertexSorting.ORTHOGRAPHIC_Z);
            RenderSystem.getModelViewStack().identity();
            RenderSystem.applyModelViewMatrix();
            RenderSystem.enableDepthTest();
            RenderSystem.depthMask(true);
            RenderSystem.enableCull();
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1F, 1F, 1F, 1F);

            PoseStack pose = new PoseStack();
            // Cobblemon's own 28px party portrait layout, scaled onto a transparent
            // 48px pixel canvas. Freeze animation time and quirks for a static image.
            float factor = PIXELS / 28F;
            pose.translate(PIXELS / 2F, -12F * factor, 0F);
            pose.scale(factor, factor, factor);
            GuiUtilsKt.drawPosablePortrait(speciesId, pose, 13F, species.getForm(state.getCurrentAspects()).getBaseScale(),
                    false, state, 0F, 0F, 0F, 0F, 0F, 0F, false, 1F, 1F, 1F, 1F);
            minecraft.renderBuffers().bufferSource().endBatch();

            image = new NativeImage(PIXELS, PIXELS, false);
            RenderSystem.bindTexture(target.getColorTextureId());
            image.downloadTexture(0, false);
            image.flipY();
            int visiblePixels = 0;
            for (int y = 0; y < PIXELS; y++) {
                for (int x = 0; x < PIXELS; x++) {
                    if ((image.getPixelRGBA(x, y) >>> 24) >= 16) visiblePixels++;
                }
            }
            // A successful draw call alone is not evidence that the model reached
            // the framebuffer. Surface a blank/clipped render as a real failure.
            if (visiblePixels < 4) throw new IllegalStateException("Empty starter portrait " + speciesId);
            texture = new DynamicTexture(image);
            image = null; // DynamicTexture owns this NativeImage from here.
            texture.setFilter(false, false);
            ResourceLocation id = ResourceLocation.fromNamespaceAndPath(EasierStarter.MOD_ID,
                    "starter_portraits/" + TEXTURE_IDS.incrementAndGet());
            minecraft.getTextureManager().register(id, texture);
            texture = null; // TextureManager now owns the texture until release.
            return new Sprite(id, true);
        } finally {
            // An optional model/layer can throw after appending some vertices. Drain
            // those vertices into this off-screen target before restoring the world,
            // without replacing the original asset/render exception if cleanup fails.
            if (target != null) {
                try {
                    target.bindWrite(true);
                    minecraft.renderBuffers().bufferSource().endBatch();
                } catch (RuntimeException cleanupFailure) {
                    LOGGER.debug("Could not drain failed starter portrait render", cleanupFailure);
                }
            }
            if (image != null) image.close();
            if (texture != null) texture.close();
            if (target != null) target.destroyBuffers();
            RenderSystem.getModelViewStack().popMatrix();
            RenderSystem.applyModelViewMatrix();
            previous.restore();
        }
    }

    public int cacheSize() { return cache.size(); }
    public int renderedCount() { return renderedCount; }
    public int failureCount() { return failureCount; }
    public int invalidationCount() { return invalidationCount; }

    public void invalidate() {
        if (closed) return;
        for (Sprite sprite : cache.values()) release(sprite);
        cache.clear();
        generatedThisFrame = false;
        invalidationCount++;
    }

    @Override
    public void close() {
        if (closed) return;
        invalidate();
        closed = true;
        INSTANCES.remove(this);
    }

    private static void release(Sprite sprite) {
        if (sprite != null && sprite.owned() && sprite.location() != null) {
            Minecraft.getInstance().getTextureManager().release(sprite.location());
        }
    }

    private record Sprite(ResourceLocation location, boolean owned) {}

    /** Restore the outer GUI's real framebuffer, projection and active clipping exactly. */
    private static final class SavedRenderState {
        private final Matrix4f projection = new Matrix4f(RenderSystem.getProjectionMatrix());
        private final VertexSorting sorting = RenderSystem.getVertexSorting();
        private final int drawTarget = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING);
        private final int readTarget = GL11.glGetInteger(GL30.GL_READ_FRAMEBUFFER_BINDING);
        private final int activeTexture = GL11.glGetInteger(GL13.GL_ACTIVE_TEXTURE);
        private final int boundTexture = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        private final int shaderTexture = RenderSystem.getShaderTexture(0);
        private final float[] color = RenderSystem.getShaderColor().clone();
        private final int[] viewport = new int[4];
        private final int[] scissorBox = new int[4];
        private final boolean scissor = GL11.glIsEnabled(GL11.GL_SCISSOR_TEST);
        private final boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        private final boolean cull = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        private final boolean blend = GL11.glIsEnabled(GL11.GL_BLEND);
        private final boolean depthWrite = GL11.glGetBoolean(GL11.GL_DEPTH_WRITEMASK);
        private final int sourceRgb = GL11.glGetInteger(GL14.GL_BLEND_SRC_RGB);
        private final int destRgb = GL11.glGetInteger(GL14.GL_BLEND_DST_RGB);
        private final int sourceAlpha = GL11.glGetInteger(GL14.GL_BLEND_SRC_ALPHA);
        private final int destAlpha = GL11.glGetInteger(GL14.GL_BLEND_DST_ALPHA);

        SavedRenderState() {
            GL11.glGetIntegerv(GL11.GL_VIEWPORT, viewport);
            GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, scissorBox);
        }

        void restore() {
            GlStateManager._glBindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, drawTarget);
            GlStateManager._glBindFramebuffer(GL30.GL_READ_FRAMEBUFFER, readTarget);
            RenderSystem.viewport(viewport[0], viewport[1], viewport[2], viewport[3]);
            RenderSystem.setProjectionMatrix(projection, sorting);
            RenderSystem.activeTexture(activeTexture);
            RenderSystem.bindTexture(boundTexture);
            RenderSystem.setShaderTexture(0, shaderTexture);
            RenderSystem.setShaderColor(color[0], color[1], color[2], color[3]);
            RenderSystem.depthMask(depthWrite);
            if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
            if (cull) RenderSystem.enableCull(); else RenderSystem.disableCull();
            RenderSystem.blendFuncSeparate(sourceRgb, destRgb, sourceAlpha, destAlpha);
            if (blend) RenderSystem.enableBlend(); else RenderSystem.disableBlend();
            if (scissor) RenderSystem.enableScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
            else RenderSystem.disableScissor();
            Lighting.setupFor3DItems();
        }
    }
}
