package com.google.wear.services.complications;
public class PlainComplicationText implements ComplicationText {
  private final CharSequence text;
  public PlainComplicationText(CharSequence t) { text = t; }
  public CharSequence getText() { return text; }
  @Override public String toString() { return String.valueOf(text); }
}
