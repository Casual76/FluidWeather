package com.google.wear.services.complications;

import android.os.OutcomeReceiver;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.Executor;

/** Può rifiutare l'elenco, tacere finché non gli si dice di rispondere, o rifiutare un solo spazio. */
public final class ComplicationsManager {
  public volatile List<ActiveComplicationConfig> active = new ArrayList<>();
  public volatile Throwable refuseList;
  public volatile boolean silent;
  public final Set<Integer> refused = new HashSet<>();
  public final Map<Integer, List<ComplicationData>> sent = Collections.synchronizedMap(new TreeMap<>());
  public volatile int asked;
  public volatile Runnable beforeList;
  public volatile Runnable beforeSend;
  private final List<Runnable> waiting = Collections.synchronizedList(new ArrayList<>());

  public void getActiveComplicationConfigsAsync(
      Executor executor, OutcomeReceiver<List<ActiveComplicationConfig>, Throwable> receiver) {
    asked++;
    List<ActiveComplicationConfig> seen = active;
    Runnable answer = () -> executor.execute(() -> {
      if (beforeList != null) beforeList.run();
      if (refuseList != null) receiver.onError(refuseList); else receiver.onResult(seen);
    });
    if (silent) waiting.add(answer); else answer.run();
  }

  public void updateComplication(
      int id, ComplicationData data, Executor executor, OutcomeReceiver<Void, Throwable> receiver) {
    if (refused.contains(id)) {
      executor.execute(() -> receiver.onError(new IllegalStateException("spazio " + id)));
      return;
    }
    if (beforeSend != null) beforeSend.run();
    sent.computeIfAbsent(id, key -> Collections.synchronizedList(new ArrayList<>())).add(data);
    executor.execute(() -> receiver.onResult(null));
  }

  public void answerLate() {
    silent = false;
    waiting.forEach(Runnable::run);
    waiting.clear();
  }
}
