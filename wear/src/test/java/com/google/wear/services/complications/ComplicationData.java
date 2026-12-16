package com.google.wear.services.complications;

import android.app.PendingIntent;
import android.content.ComponentName;
import android.graphics.drawable.Icon;
import android.os.PersistableBundle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.TreeMap;

/** Tiene i campi ricevuti e li scrive in ordine, così i nostri dati si confrontano con quelli di AndroidX. */
public final class ComplicationData {
  private final int type;
  private final TreeMap<String, Object> fields;

  private ComplicationData(int type, TreeMap<String, Object> fields) {
    this.type = type;
    this.fields = fields;
  }

  public int getType() { return type; }

  private static String show(Object value) {
    if (value instanceof int[]) return Arrays.toString((int[]) value);
    if (value instanceof Icon) return "icona " + ((Icon) value).getResPackage() + "/" + ((Icon) value).getResId();
    if (value instanceof Collection) {
      StringBuilder text = new StringBuilder("[");
      for (Object item : (Collection<?>) value) text.append("\n    ").append(show(item));
      return text.append("]").toString();
    }
    return String.valueOf(value);
  }

  @Override public String toString() {
    StringBuilder text = new StringBuilder("tipo " + type + " {");
    for (Map.Entry<String, Object> field : fields.entrySet()) {
      if (field.getValue() != null) text.append(field.getKey()).append('=').append(show(field.getValue())).append("; ");
    }
    return text.append('}').toString();
  }

  /** AndroidX chiama tutti questi metodi, anche per i campi che non usiamo. */
  public static final class Builder {
    private final int type;
    private final TreeMap<String, Object> fields = new TreeMap<>();

    public Builder(int type) { this.type = type; }

    public Builder(ComplicationData data) {
      type = data.type;
      fields.putAll(data.fields);
    }

    public ComplicationData build() { return new ComplicationData(type, new TreeMap<>(fields)); }

    private Builder put(String name, Object value) {
      fields.put(name, value);
      return this;
    }

    public Builder setTimelineEntries(Collection<ComplicationData> v) {
      return put("TimelineEntries", v == null ? null : new ArrayList<>(v));
    }

    public Builder setShortText(ComplicationText v) { return put("ShortText", v); }
    public Builder setShortTitle(ComplicationText v) { return put("ShortTitle", v); }
    public Builder setLongText(ComplicationText v) { return put("LongText", v); }
    public Builder setLongTitle(ComplicationText v) { return put("LongTitle", v); }
    public Builder setContentDescription(ComplicationText v) { return put("ContentDescription", v); }
    public Builder setIcon(Icon v) { return put("Icon", v); }
    public Builder setBurnInProtectionIcon(Icon v) { return put("BurnInProtectionIcon", v); }
    public Builder setSmallImage(Icon v) { return put("SmallImage", v); }
    public Builder setBurnInProtectionSmallImage(Icon v) { return put("BurnInProtectionSmallImage", v); }
    public Builder setLargeImage(Icon v) { return put("LargeImage", v); }
    public Builder setSmallImageStyle(int v) { return put("SmallImageStyle", v); }
    public Builder setTapAction(PendingIntent v) { return put("TapAction", v); }
    public Builder setDataSource(ComponentName v) { return put("DataSource", v); }
    public Builder setDisplayPolicy(int v) { return put("DisplayPolicy", v); }
    public Builder setPersistencePolicy(int v) { return put("PersistencePolicy", v); }
    public Builder setColorRamp(int[] v) { return put("ColorRamp", v); }
    public Builder setColorRampInterpolated(boolean v) { return put("ColorRampInterpolated", v); }
    public Builder setRangedValue(float v) { return put("RangedValue", v); }
    public Builder setRangedMinValue(float v) { return put("RangedMinValue", v); }
    public Builder setRangedMaxValue(float v) { return put("RangedMaxValue", v); }
    public Builder setRangedValueType(int v) { return put("RangedValueType", v); }
    public Builder setTargetValue(float v) { return put("TargetValue", v); }
    public Builder setStartDateTimeMillis(long v) { return put("StartDateTimeMillis", v); }
    public Builder setEndDateTimeMillis(long v) { return put("EndDateTimeMillis", v); }
    public Builder setExtras(PersistableBundle v) { return put("Extras", v); }
    public Builder setInvalidatedData(ComplicationData v) { return put("InvalidatedData", v); }
    public Builder setPlaceholder(ComplicationData v) { return put("Placeholder", v); }
    public Builder setTapActionLostDueToSerialization(boolean v) { return put("TapActionLostDueToSerialization", v); }
    public Builder setElementBackgroundColor(int v) { return put("ElementBackgroundColor", v); }
    public Builder setElementColors(int[] v) { return put("ElementColors", v); }
    public Builder setElementWeights(float[] v) { return put("ElementWeights", v); }
    public Builder setTimelineStartEpochSecond(long v) { return put("TimelineStartEpochSecond", v); }
    public Builder setTimelineEndEpochSecond(long v) { return put("TimelineEndEpochSecond", v); }
  }
}
