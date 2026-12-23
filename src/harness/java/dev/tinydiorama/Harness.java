package dev.tinydiorama;

import java.lang.reflect.Method;
import java.nio.file.*;
import java.util.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.*;
import net.minecraft.client.gui.screens.worldselection.*;
import net.minecraft.client.input.*;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.StructureTags;

/** Test only: visits a few places, opens the photo mode with the real key, uses the mouse, takes photos, then quits. */
public class Harness implements ClientModInitializer {
	record Shot(String name, int size, Settings.Shape shape, Settings.Light light, Settings.Backdrop backdrop, String act) {}
	record Place(String name, String[] commands, int delay, Shot... shots) {}
	static Shot s(String n, int size, Settings.Shape sh, Settings.Light l, Settings.Backdrop b, String act) { return new Shot(n, size, sh, l, b, act); }

	final List<Place> places = new ArrayList<>();
	int tick, place = -1, shot, phase, wait; long opened; boolean started, skip; volatile BlockPos village;

	static Object field(Object o, String n) throws Exception { var f = o.getClass().getDeclaredField(n); f.setAccessible(true); return f.get(o); }
	static void set(Object o, String n, Object v) throws Exception { var f = o.getClass().getDeclaredField(n); f.setAccessible(true); f.set(o, v); }
	static void call(Object o, String name, Object... args) throws Exception {
		for (Method m : o.getClass().getDeclaredMethods()) if (m.getName().equals(name) && m.getParameterCount() == args.length) { m.setAccessible(true); m.invoke(o, args); return; }
		throw new IllegalStateException(name);
	}
	void screenshot(Minecraft mc, String name) {
		Screenshot.takeScreenshot(mc.gameRenderer.mainRenderTarget(), img -> { try (img) { Files.createDirectories(Path.of("shots")); img.writeToFile(Path.of("shots", name + ".png")); } catch (Exception e) { e.printStackTrace(); } });
	}
	static void log(String s) { System.out.println("HARNESS " + s); }

	public void onInitializeClient() {
		if (Boolean.getBoolean("harness.production")) net.minecraft.SharedConstants.IS_RUNNING_IN_IDE = false;
		ClientTickEvents.END_CLIENT_TICK.register(mc -> { try { this.run(mc); } catch (Throwable t) { t.printStackTrace(); log("FAIL"); mc.stop(); } });
	}

	void run(Minecraft mc) throws Exception {
		if (mc.gui.overlay() != null) { tick = 0; return; }
		tick++;
		if (!started) {
			if (tick < 40) return;
			if (mc.level == null) {
				if (tick == 40) CreateWorldScreen.openFresh(mc, () -> {});
				if (tick > 45 && mc.gui.screen() instanceof CreateWorldScreen c) { c.getUiState().setSeed("tinydiorama"); c.getUiState().setGameMode(WorldCreationUiState.SelectedGameMode.CREATIVE); call(c, "onCreate"); }
				if (tick > 2400) throw new IllegalStateException("no world " + mc.gui.screen());
				return;
			}
			if (mc.player == null || mc.player.tickCount < 60 || mc.gui.screen() != null) { if (mc.gui.screen() instanceof net.minecraft.client.gui.screens.PauseScreen) mc.gui.setScreen(null); return; }
			started = true;
			mc.options.pauseOnLostFocus = false; mc.options.renderDistance().set(12);
			var server = mc.getSingleplayerServer();
			server.execute(() -> { village = server.overworld().findNearestMapStructure(StructureTags.VILLAGE, BlockPos.ZERO, 100, false); });
			return;
		}
		if (village == null) return;
		if (places.isEmpty()) {
			String at = village.getX() + 24 + " ~ " + (village.getZ() + 24);
			String v = "execute positioned " + (village.getX() + 8) + " 0 " + (village.getZ() + 8) + " positioned over motion_blocking_no_leaves run tp @a ~ ~ ~ 30 5";
			places.add(new Place("travel", new String[]{"time set noon", "gamerule advance_time false", "weather clear", "gamemode spectator @a", "tp @a " + (village.getX() + 8) + " 120 " + (village.getZ() + 8)}, 160));
			places.add(new Place("village", new String[]{"gamemode creative @a", v, "execute at @a run fill ~3 ~ ~3 ~8 ~4 ~8 oak_planks hollow", "execute at @a run fill ~3 ~1 ~5 ~3 ~2 ~6 glass", "execute at @a run fill ~5 ~1 ~3 ~6 ~2 ~3 glass_pane", "execute at @a run setblock ~6 ~1 ~6 lantern", "execute at @a run setblock ~-3 ~ ~2 torch", "execute at @a run setblock ~-4 ~ ~-3 glowstone", "execute at @a run setblock ~2 ~ ~-5 campfire", "execute at @a run setblock ~-6 ~ ~4 soul_lantern", "execute at @a run setblock ~5 ~ ~-3 sea_lantern"}, 40,
				s("day48", 48, Settings.Shape.SQUARE, Settings.Light.WORLD, Settings.Backdrop.STUDIO, "move"),
				s("night32", 32, Settings.Shape.ROUND, Settings.Light.NIGHT, Settings.Backdrop.DARK, "photo"),
				s("globe32", 32, Settings.Shape.GLOBE, Settings.Light.DAY, Settings.Backdrop.STUDIO, "video"),
				s("globenight48", 48, Settings.Shape.GLOBE, Settings.Light.NIGHT, Settings.Backdrop.DARK, "photo"),
				s("cancel24", 24, Settings.Shape.SQUARE, Settings.Light.SUNSET, Settings.Backdrop.SKY, "cancel")));
			places.add(new Place("cave", new String[]{"execute at @a run fill ~-6 0 ~-6 ~6 5 ~6 air", "tp @a ~ 0 ~", "execute at @a run setblock ~3 0 ~3 torch"}, 60,
				s("cave32", 32, Settings.Shape.ROUND, Settings.Light.DAY, Settings.Backdrop.DARK, "")));
			places.add(new Place("nether", new String[]{"execute in the_nether run tp @a 0 70 0", "execute in the_nether run fill -4 69 -4 4 69 4 netherrack", "execute in the_nether run fill -4 70 -4 4 74 4 air", "execute in the_nether run fill 2 69 -3 4 69 3 lava"}, 160,
				s("nether48", 48, Settings.Shape.SQUARE, Settings.Light.WORLD, Settings.Backdrop.DARK, "")));
			if (Boolean.getBoolean("harness.fair")) {
				places.removeIf(p -> p.name.equals("nether"));
				for (int i = 0; i < places.size(); i++) if (places.get(i).shots.length > 0) {
					Place p = places.get(i);
					places.set(i, new Place(p.name, p.commands, p.delay, s("own48", 48, Settings.Shape.SQUARE, Settings.Light.DAY, Settings.Backdrop.STUDIO, ""), s("server48", 48, Settings.Shape.SQUARE, Settings.Light.DAY, Settings.Backdrop.STUDIO, "")));
				}
			}
			log("village " + at);
		}
		if (place < 0 || skip || (places.get(place).shots.length > 0 && shot >= places.get(place).shots.length && phase == 0)) {
			skip = false;
			if (++place >= places.size()) { log("DONE"); mc.stop(); return; }
			shot = 0; wait = places.get(place).delay; phase = 0;
			var server = mc.getSingleplayerServer(); String[] cmds = places.get(place).commands;
			server.execute(() -> { var p = server.getPlayerList().getPlayers().getFirst(); for (String c : cmds) server.getCommands().performPrefixedCommand(p.createCommandSourceStack().withPermission(net.minecraft.server.permissions.LevelBasedPermissionSet.OWNER), c); });
			return;
		}
		if (mc.gui.screen() != null && !(mc.gui.screen() instanceof DioramaScreen)) mc.gui.setScreen(null); // someone typed into the test window
		if (wait-- > 0) return;
		if (places.get(place).shots.length == 0) { shot = 0; wait = 0; skip = true; return; }
		Shot s = places.get(place).shots[shot];
		String name = places.get(place).name + "_" + s.name;
		if (phase == 0) {
			if (shot == 0) { mc.gameRenderer.mainCamera(); screenshot(mc, name + "_world"); }
			if (Boolean.getBoolean("harness.fair")) { boolean server = s.name.startsWith("server"); Snapshot.onServer = () -> server; }
			Settings.blur = 0.4F; Settings.figures = true; Settings.size = s.size; Settings.shape = s.shape; Settings.light = s.light; Settings.backdrop = s.backdrop;
			KeyMapping.click(com.mojang.blaze3d.platform.InputConstants.getKey("key.keyboard.f9"));
			opened = System.currentTimeMillis(); phase = 1; return;
		}
		if (!(mc.gui.screen() instanceof DioramaScreen screen)) { if (System.currentTimeMillis() - opened > 5000) throw new IllegalStateException("not opened " + mc.gui.screen()); return; }
		DioramaScene scene = (DioramaScene)field(screen, "scene");
		if (phase == 1) {
			if (scene == null && (boolean)field(screen, "building")) { if (System.currentTimeMillis() - opened > 30000) throw new IllegalStateException("slow"); return; }
			log(name + " ms=" + (System.currentTimeMillis() - opened) + " problem=" + field(screen, "problem") + (scene == null ? "" : " h=" + scene.world.height + " be=" + scene.world.blockEntities.size() + " ent=" + scene.world.entities.size()));
			phase = 2; wait += 25; return;
		}
		if (phase == 2) {
			log(name + " fps=" + mc.getFps()); screenshot(mc, name); phase = 3; wait = 4;
			return;
		}
		if (phase == 3) {
			var wf = com.mojang.blaze3d.platform.Window.class.getDeclaredField("focused"); wf.setAccessible(true); wf.setBoolean(mc.getWindow(), true);
			long w = mc.getWindow().handle(); double sc = mc.getWindow().getGuiScale(), cx = screen.width * sc * 0.6, cy = screen.height * sc * 0.5;
			String before = field(screen, "yaw") + "/" + field(screen, "pitch") + "/" + field(screen, "zoom") + "/" + field(screen, "targetX") + "/" + field(screen, "focusX");
			mouse(mc, w, cx, cy, 0, 150, -40); mouse(mc, w, cx, cy, 1, 30, 20); mouse(mc, w, cx, cy, 0, 0, 0);
			call(mc.mouseHandler, "onScroll", w, 0.0, 4.0);
			log(name + " mouse " + before + " -> " + field(screen, "yaw") + "/" + field(screen, "pitch") + "/" + field(screen, "zoom") + "/" + field(screen, "targetX") + "/" + field(screen, "focusX"));
			phase = 4; wait = 8; return;
		}
		if (phase == 4) { screenshot(mc, name + "_zoom"); phase = 5; wait = 3; return; }
		if (phase == 5) {
			call(screen, "resetView");
			if (s.act.equals("move")) { move = 0; phase = 10; return; }
			if (s.act.equals("photo")) press(mc, screen, "Save Photo");
			if (s.act.equals("video") || s.act.equals("cancel")) { press(mc, screen, "Save Video"); opened = System.currentTimeMillis(); filmed = 0; phase = 20; return; }
			phase = 6; wait = s.act.equals("photo") ? 40 : 2; return;
		}
		if (phase == 10) { // holds the arrow keys like key repeat does
			if (move == 0) log(name + " before origin " + scene.world.originX + "/" + scene.world.originZ);
			if (move < 30) { key(mc, move < 15 ? 82 : 79, move == 0 ? 1 : 2); move++; return; }
			if ((boolean)field(screen, "building")) return;
			log(name + " moved origin " + scene.world.originX + "/" + scene.world.originZ + " shift " + field(screen, "shiftX") + "/" + field(screen, "shiftZ") + " scene " + scene.world.shiftX + "/" + scene.world.shiftZ + " zoom " + field(screen, "zoom"));
			phase = 11; wait = 6; return;
		}
		if (phase == 11) { screenshot(mc, name + "_moved"); phase = 12; wait = 3; return; }
		if (phase == 12) { press(mc, screen, "Reset View"); phase = 13; wait = 15; return; }
		if (phase == 13) { log(name + " reset scene " + scene.world.shiftX + "/" + scene.world.shiftZ); phase = 6; return; }
		if (phase == 20) {
			VideoRecorder video = (VideoRecorder)field(screen, "video"); long ms = System.currentTimeMillis() - opened;
			if (ms > 90000) throw new IllegalStateException("video slow");
			if (s.act.equals("cancel")) { if (ms < 700) return; log(name + " percent " + video.percent()); key(mc, 41, 1); log(name + " canceled video=" + field(screen, "video") + " open=" + (mc.gui.screen() == screen)); phase = 6; wait = 10; return; }
			if (video != null) { if (!video.isFilming() && filmed == 0) { filmed = ms; } if (ms > 2000 && !shown) { shown = true; screenshot(mc, name + "_filming"); } return; }
			log(name + " filmed after " + filmed + " ms, saved after " + ms + " ms, fps " + mc.getFps()); phase = 6; wait = 2; return;
		}
		if (phase == 6) { var m = field(screen, "message"); log(name + " message=" + (m == null ? null : ((net.minecraft.network.chat.Component)m).getString())); screen.onClose(); shot++; phase = 0; wait = 10; }
	}

	int move; long filmed; boolean shown;
	void key(Minecraft mc, int key, int action) throws Exception { call(mc.keyboardHandler, "keyPress", mc.getWindow().handle(), action == 2 ? -1 : action, new KeyEvent(key, 0, 0)); }
	void press(Minecraft mc, DioramaScreen screen, String text) throws Exception {
		for (var c : List.copyOf(screen.children())) if (c instanceof net.minecraft.client.gui.components.Button b && b.getMessage().getString().equals(text)) { mouse(mc, mc.getWindow().handle(), (b.getX() + 20) * mc.getWindow().getGuiScale(), (b.getY() + 5) * mc.getWindow().getGuiScale(), 0, 0, 0); return; }
		throw new IllegalStateException("no button " + text);
	}

	void mouse(Minecraft mc, long w, double x, double y, int button, double dx, double dy) throws Exception {
		call(mc.mouseHandler, "onMove", w, x, y, 0.0, 0.0); call(mc.mouseHandler, "handleAccumulatedMovement");
		call(mc.mouseHandler, "onButton", w, new MouseButtonInfo(button == 0 ? 1 : 3, 0), 1);
		if (dx != 0 || dy != 0) { call(mc.mouseHandler, "onMove", w, x + dx, y + dy, dx, dy); call(mc.mouseHandler, "handleAccumulatedMovement"); }
		call(mc.mouseHandler, "onButton", w, new MouseButtonInfo(button == 0 ? 1 : 3, 0), 0);
	}
}
