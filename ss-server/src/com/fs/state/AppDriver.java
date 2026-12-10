package com.fs.state;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.fs.util.DoNotObfuscate;

public class AppDriver implements DoNotObfuscate {
    public static final String EXIT_STATE = "EXIT_STATE";
    private static AppDriver instance;

    protected Map<Object, Object> session = new HashMap<>();
    protected Map<String, AppState> states = new HashMap<>();
    protected List<AppState> statesInOrder = new ArrayList<>();
    protected String startStateID;
    private AppState currState;

    public static synchronized AppDriver getInstance() {
        if (instance == null) {
            instance = new AppDriver();
        }
        return instance;
    }

    private AppDriver() {}

    public void addState(AppState state) {
        if (state == null) return;
        String id = state.getID();
        if ("Title Screen State".equals(id)) {
            try {
                AppState serverState = (AppState) Class.forName("ssmp.server.ServerHeadlessState")
                        .getDeclaredConstructor().newInstance();
                states.put(id, serverState);
                statesInOrder.add(serverState);
                System.out.println("[ss-server] Intercepted Title Screen State -> ServerHeadlessState");
                return;
            } catch (Throwable t) {
                throw new RuntimeException("Failed to instantiate ServerHeadlessState", t);
            }
        }
        states.put(id, state);
        statesInOrder.add(state);
    }

    public void setStartState(String id) {
        this.startStateID = id;
    }

    public AppState getCurrentState() {
        return currState;
    }

    public AppState getState(String id) {
        return states.get(id);
    }

    public Map<Object, Object> getSession() {
        return session;
    }

    public void begin() throws Exception {
        String nextId = startStateID;
        while (nextId != null && !EXIT_STATE.equals(nextId)) {
            AppState next = states.get(nextId);
            if (next == null) {
                throw new IllegalStateException("Unknown AppState: " + nextId);
            }
            currState = next;
            System.out.println("[ss-server] Entering AppState: " + nextId);
            currState.init(session);
            nextId = currState.traverse();
        }
        System.out.println("[ss-server] AppDriver exited cleanly.");
    }
}
