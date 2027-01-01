package rip.antimatter.shaders.compat.dh;

import com.seibel.distanthorizons.api.enums.config.EDhApiDepthDirection;
import com.seibel.distanthorizons.api.enums.config.EDhApiDepthRange;
import com.seibel.distanthorizons.api.enums.config.EDhApiRenderingApi;
import com.seibel.distanthorizons.api.enums.rendering.EDhApiTerrainVertexFormat;
import com.seibel.distanthorizons.api.interfaces.block.IDhApiBlockStateWrapper;
import com.seibel.distanthorizons.api.interfaces.render.IDhApiBlazeTextureWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.AbstractDhApiRenderDefinition;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiAntiAliasRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiBlockTextureAtlas;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiDebugWireframeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFarFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiFogRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiGenericRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiMetaRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiModelTable;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiSsaoRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTerrainRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiTestTriangleRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.IDhApiVanillaFadeRenderer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiGenericObjectVertexBufferContainer;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiTerrainContainerUniformBufferWrapper;
import com.seibel.distanthorizons.api.interfaces.render.renderDef.objects.IDhApiVertexBufferWrapper;

/**
 * Distant Horizons' own OpenGL renderer as it is, except that its land comes in vertex buffers. From 3.5.0 on (API 7.4) it lies in a
 * texture its own program takes apart, and a pack's program would read an empty buffer: the graphics driver ends the game over that.
 * Only loaded with an API that has that layout.
 */
final class OldLayout extends AbstractDhApiRenderDefinition {
    private final AbstractDhApiRenderDefinition own;

    OldLayout(AbstractDhApiRenderDefinition own) {
        this.own = own;
    }

    @Override
    public EDhApiTerrainVertexFormat getTerrainVertexFormat() {
        return EDhApiTerrainVertexFormat.POS_META_COLOR_MATERIAL_NORMAL_TEXTURE_OFFSET;
    }

    @Override
    public String getName() {
        return own.getName();
    }

    @Override
    public EDhApiDepthDirection getDepthDirection() {
        return own.getDepthDirection();
    }

    @Override
    public EDhApiDepthRange getDepthRange() {
        return own.getDepthRange();
    }

    @Override
    public EDhApiRenderingApi getRenderApi() {
        return own.getRenderApi();
    }

    @Override
    public boolean isNativeRenderer() {
        return own.isNativeRenderer();
    }

    @Override
    public int getBlockId(IDhApiBlockStateWrapper state) {
        return own.getBlockId(state);
    }

    @Override
    public IDhApiMetaRenderer getMetaRenderer() {
        return own.getMetaRenderer();
    }

    @Override
    public IDhApiTerrainRenderer getTerrainRenderer() {
        return own.getTerrainRenderer();
    }

    @Override
    public IDhApiSsaoRenderer getSsaoRenderer() {
        return own.getSsaoRenderer();
    }

    @Override
    public IDhApiFogRenderer getFogRenderer() {
        return own.getFogRenderer();
    }

    @Override
    public IDhApiFarFadeRenderer getFarFadeRenderer() {
        return own.getFarFadeRenderer();
    }

    @Override
    public IDhApiAntiAliasRenderer getAntiAliasRenderer() {
        return own.getAntiAliasRenderer();
    }

    @Override
    public IDhApiDebugWireframeRenderer getDebugWireframeRenderer() {
        return own.getDebugWireframeRenderer();
    }

    @Override
    public IDhApiVanillaFadeRenderer getVanillaFadeRenderer() {
        return own.getVanillaFadeRenderer();
    }

    @Override
    public IDhApiTestTriangleRenderer getTestTriangleRenderer() {
        return own.getTestTriangleRenderer();
    }

    @Override
    public IDhApiGenericRenderer getGenericRenderer() {
        return own.getGenericRenderer();
    }

    @Override
    public IDhApiBlockTextureAtlas getTextureAtlasWrapper() {
        return own.getTextureAtlasWrapper();
    }

    @Override
    public IDhApiModelTable getModelTableWrapper() {
        return own.getModelTableWrapper();
    }

    @Override
    public IDhApiBlazeTextureWrapper getDepthTextureWrapper() {
        return own.getDepthTextureWrapper();
    }

    @Override
    public IDhApiVertexBufferWrapper createVboWrapper(String name) {
        return own.createVboWrapper(name);
    }

    @Override
    public IDhApiTerrainContainerUniformBufferWrapper createLodContainerUniformWrapper() {
        return own.createLodContainerUniformWrapper();
    }

    @Override
    public IDhApiGenericObjectVertexBufferContainer createGenericObjectVboContainer() {
        return own.createGenericObjectVboContainer();
    }

    @Override
    public int getPriority() {
        return 50;
    }
}
