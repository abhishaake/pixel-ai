package com.av.pixel.engines;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/** All companies we can send work to, by the name that a model record uses. */
@Component
public class Engines {

    private final Map<String, Engine> byName;

    public Engines (List<Engine> engines) {
        byName = engines.stream().collect(Collectors.toMap(Engine::provider, Function.identity()));
    }

    /** @return null when we do not know this company. It may be off, see {@link Engine#isOn()} */
    public Engine of (String provider) {
        return provider == null ? null : byName.get(provider);
    }
}
