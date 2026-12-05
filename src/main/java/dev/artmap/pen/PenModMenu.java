package dev.artmap.pen;

import com.terraformersmc.modmenu.api.ConfigScreenFactory;
import com.terraformersmc.modmenu.api.ModMenuApi;
import com.terraformersmc.modmenu.api.UpdateChecker;

public final class PenModMenu implements ModMenuApi {
    @Override
    public UpdateChecker getUpdateChecker() {
        return new PenReleaseChecker();
    }

    @Override
    public ConfigScreenFactory<?> getModConfigScreenFactory() {
        return parent -> PenConfigScreen.build(ArtMapPenClient.config()).generateScreen(parent);
    }
}
