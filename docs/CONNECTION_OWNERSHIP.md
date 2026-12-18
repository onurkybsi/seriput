# Connection ownership

The server thread accepts every connection. In multi-reactor mode, it assigns
each connection to an I/O worker in round-robin order.

| Responsibility           | Single reactor  | Multi-reactor        |
|--------------------------|-----------------|----------------------|
| Accept connections       | Server thread   | Server thread        |
| Register client channels | Server selector | I/O worker selector  |
| Read and write           | Server thread   | Assigned I/O worker  |
| Close connections        | Server thread   | Assigned I/O worker  |

During shutdown, the server asks each I/O worker to stop. Each worker closes
its registered connections and any channels still waiting for registration.
