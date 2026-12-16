package com.google.wear.services.complications;
import android.content.ComponentName;
public final class ComplicationSlotConfig {
  private final int id, type; private final ComponentName provider;
  public ComplicationSlotConfig(int id, int type, ComponentName provider) { this.id = id; this.type = type; this.provider = provider; }
  public int getDataType() { return type; }
  public int getId() { return id; }
  public ComponentName getProviderComponent() { return provider; }
  public int getWatchFaceSlotId() { return id + 1000; }
}
