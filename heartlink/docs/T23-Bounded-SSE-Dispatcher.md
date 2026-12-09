# T23 bounded SSE dispatcher

`GET /api/v1/notifications/stream` remains an authenticated, process-local SSE stream. T23 bounds the number of open connections and moves emitter writes off the match transaction's after-commit callback.

## Capacity settings

| Property | Environment variable | Default |
| --- | --- | ---: |
| `app.notification.stream.maximum-connections` | `HEARTLINK_SSE_MAX_CONNECTIONS` | `1000` |
| `app.notification.stream.maximum-connections-per-user` | `HEARTLINK_SSE_MAX_CONNECTIONS_PER_USER` | `3` |
| `app.notification.stream.dispatcher-threads` | `HEARTLINK_SSE_DISPATCHER_THREADS` | `4` |
| `app.notification.stream.dispatch-queue-capacity` | `HEARTLINK_SSE_DISPATCH_QUEUE_CAPACITY` | `512` |

These are per-process bounds. T24 should measure them under mixed loads before treating the defaults as capacity targets.

## Rejection and recovery

- A connection over either cap is rejected with HTTP `429` and `STREAM_CONNECTION_LIMIT`.
- The dispatcher uses a fixed-size executor and an `ArrayBlockingQueue`; it never runs a rejected delivery on the caller thread.
- If the queue is full, the affected connection is closed so a slow reader cannot grow memory without bound. The client recovers missed notification hints from `GET /api/v1/notifications` after reconnecting.
- Completion, timeout, send error, rejection and shutdown remove connections idempotently.

## Event port and metrics

`UserEventPort.publish(userId, eventId, eventName, data)` is non-blocking and process-local. Callers that publish transaction-backed events must invoke the port after commit. Match notifications already use an explicit `AFTER_COMMIT` listener and retain the `match.created` event ID and payload.

Metrics use fixed labels and contain no user IDs:

- `heartlink.notification.stream.connections`
- `heartlink.notification.stream.dispatch.queue`
- `heartlink.notification.stream.dispatch.active`
- `heartlink.notification.stream.connections.rejected{limit=user|global}`
- `heartlink.notification.stream.dispatch.rejected`
- Existing `heartlink.events` delivered/failed notification counters

The dispatcher is best-effort and single-instance. REST notification history remains the recovery path; T23 does not add cross-instance delivery.
