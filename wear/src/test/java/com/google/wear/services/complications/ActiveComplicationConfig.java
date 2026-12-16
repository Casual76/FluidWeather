package com.google.wear.services.complications;
public final class ActiveComplicationConfig {
  private final ComplicationSlotConfig config;
  public ActiveComplicationConfig(ComplicationSlotConfig c) { config = c; }
  public ComplicationSlotConfig getConfig() { return config; }
  public int getTargetWatchFaceSafety() { return 0; }
}
