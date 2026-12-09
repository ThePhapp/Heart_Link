package com.example.heartlink.notification;

/** Non-blocking boundary for publishing a user-scoped SSE hint. */
public interface UserEventPort {
    /** Enqueues the event for the user's local stream connections; it never performs network I/O inline. */
    void publish(Long userId, String eventId, String eventName, Object data);
}
