package app.nomaddex.privileged;

import android.view.Surface;

interface INomadDexService {
    String startSession();
    void stopSession();
    String listDisplays();
    void mirrorDisplay(int displayId, in Surface surface, int width, int height);
    void stopMirroring();
}
