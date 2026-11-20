package com.teoe.map.render;

import com.teoe.map.session.MapSession;
import com.teoe.map.view.Camera;
import com.teoe.map.view.MapView;

/**
 * Quello che serve a un {@link MapLayer} per disegnare un frame.
 *
 * @param camera  la camera della vista (spazio della vista in chunk, schermo in pixel della GUI)
 * @param width   larghezza dello schermo in pixel della GUI
 * @param height  altezza dello schermo in pixel della GUI
 * @param level   livello LOD scelto per lo spazio della vista (SPEC §7.1); un layer con un'altra scala di coordinate
 *                lo converte (es. Nether nell'overlay: {@code level − 3})
 * @param view    la vista disegnata
 * @param session la sessione corrente (mai {@code null}: senza sessione i layer non vengono disegnati)
 * @param cache   la cache delle texture della mappa; {@code tickUploads()} è già stato chiamato per questo frame
 */
public record LayerRenderContext(Camera camera, int width, int height, int level, MapView view, MapSession session,
		TileTextureCache cache) {
}
