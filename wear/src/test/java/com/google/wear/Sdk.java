package com.google.wear;

import android.content.Context;

/** Gestore finto. Le classi vere stanno solo nel sistema di Wear OS, quindi Robolectric non le ha. */
public final class Sdk {
  public static Object manager;
  public static Error missing;

  @SuppressWarnings("unchecked")
  public static <T> T getWearManager(Context context, Class<T> type) {
    if (missing != null) throw missing;
    return (T) manager;
  }
}
