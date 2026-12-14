package io.featureintel.featuremap;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

@RestController
class FeatureMapController {

    private final FeatureMapService maps;

    FeatureMapController(FeatureMapService maps) {
        this.maps = maps;
    }

    @GetMapping("/api/v1/projects/{key}/map")
    FeatureMapView map(@PathVariable String key) {
        return maps.build(key);
    }
}
