package dev.tinydiorama;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry;
import net.minecraft.client.KeyMapping;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class TinyDiorama implements ClientModInitializer {
	public static final Logger LOGGER = LoggerFactory.getLogger("tiny-diorama");

	@Override
	public void onInitializeClient() {
		Settings.load();
		PictureInPictureRendererRegistry.register(context -> new DioramaRenderer());
		KeyMapping open = KeyMappingHelper.registerKeyMapping(
				new KeyMapping("key.tiny-diorama.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, KeyMapping.Category.MISC));
		ClientTickEvents.END_CLIENT_TICK.register(mc -> {
			while (open.consumeClick()) {
				if (mc.level != null && mc.player != null && mc.gui.screen() == null) {
					mc.gui.setScreen(new DioramaScreen());
				}
			}
		});
	}
}
