package com.bedwarsqol.event;

/** Listener order for {@link EventDispatcher}, highest first. */
public enum EventPriority {
    HIGHEST,
    HIGH,
    NORMAL,
    LOW,
    LOWEST
}
