package com.teoe.map;

import com.teoe.map.action.MapActions;
import com.teoe.map.blocks.BlockMapping;
import com.teoe.map.blocks.MappedAreas;
import com.teoe.map.bridge.GameHost;
import com.teoe.map.checkpoint.Checkpoints;
import com.teoe.map.classify.Classifiers;
import com.teoe.map.config.Keybinds;
import com.teoe.map.config.TeoeMapConfig;
import com.teoe.map.debug.DebugCommands;
import com.teoe.map.debug.DebugOverlay;
import com.teoe.map.draw.Drawings;
import com.teoe.map.elytra.ElytraPilot;
import com.teoe.map.elytra.ElytraWorld;
import com.teoe.map.elytra.look.RotationControl;
import com.teoe.map.elytra.render.ElytraWorldRenderer;
import com.teoe.map.hide.HiddenAreas;
import com.teoe.map.highway.Highways;
import com.teoe.map.importer.ImportController;
import com.teoe.map.minimap.Minimap;
import com.teoe.map.nav.GoalTools;
import com.teoe.map.nav.NavActions;
import com.teoe.map.nav.NavQuickClick;
import com.teoe.map.nav.Navigation;
import com.teoe.map.pin.Pins;
import com.teoe.map.session.ConsoleBinding;
import com.teoe.map.session.LinkBinding;
import com.teoe.map.session.SessionManager;
import com.teoe.map.stats.Stats;
import com.teoe.map.view.MapController;

import net.fabricmc.api.ClientModInitializer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class TeoeMapClient implements ClientModInitializer {
	public static final String MOD_ID = "teoe_map";

	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	@Override
	public void onInitializeClient() {
		TeoeMapConfig.get(); // legge (o crea) config/teoe_map.json
		Keybinds.register();
		Classifiers.initFromSystemProperty();
		SessionManager.init();
		LinkBinding.init(); // condivisione tra istanze (WP-117): parte a CLIENT_STARTED, anche nel menu principale
		ConsoleBinding.init(); // console web (WP-134), dopo LinkBinding: ne usa opzioni e stanza
		BlockMapping.init(MappedAreas.get()); // blocchi dei chunk nelle aree mappate (WP-127), dopo SessionManager
		Checkpoints.init(); // dopo SessionManager: al JOIN la sessione è già aperta
		Pins.init(); // pin del giocatore (WP-79), come i checkpoint
		Highways.init(); // dopo SessionManager: highway della mappa lette sul thread di IO (WP-94)
		Navigation.init(); // coda di navigazione (SPEC §15), come i checkpoint
		ElytraWorld.init(); // contesto del pathfinder elytra del Nether (WP-32)
		RotationControl.init(); // rotazioni del pilota elytra con free look (WP-33)
		ElytraPilot.init(); // dopo RotationControl: l'aim processor fa tick prima del pilota (WP-33)
		Stats.init(); // statistiche del mondo (WP-157), dopo SessionManager, Navigation e ElytraPilot
		ElytraWorldRenderer.init(); // volo e anteprima elytra disegnati nel mondo (WP-36)
		MapController.init();
		Minimap.init(); // dopo MapController: ne usa vista, zoom e cache
		MapActions.init(); // menu contestuale con le azioni di action (WP-49: azioni interne)
		NavActions.register(MapActions.registry()); // le azioni di navigazione (action non dipende da nav)
		NavQuickClick.init(); // dopo MapActions: click della rotellina sulla mappa (WP-31)
		GoalTools.init(); // dopo MapController: strumenti ed elenco del Goal Manager (WP-144)
		Drawings.init(); // dopo MapActions: forme della modalità mappa, store per mondo e menu del tasto destro (WP-95)
		MappedAreas.init(); // aree mappate della modalità mappa per mondo (WP-126), come i disegni
		HiddenAreas.init(); // aree nascoste della mappa per mondo (WP-108), come i disegni
		ImportController.init(); // import dei chunk di XaeroPlus dalla config: il DISCONNECT lo interrompe (WP-98)
		DebugCommands.init(); // /teoemap … solo con -Dteoe_map.debugCommands=true, tranne elytra dump, debug e hide|show|delete (WP12, WP-49, WP-53, WP-107, WP-108)
		DebugOverlay.init(); // dopo MapController: si disegna sopra la mappa
		GameHost.init(); // in fondo (WP-49): API pubblica pronta, poi i plugin dell'entrypoint "teoe_map"
	}
}
