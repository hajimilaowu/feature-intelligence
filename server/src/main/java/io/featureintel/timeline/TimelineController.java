package io.featureintel.timeline;

import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/projects/{key}")
class TimelineController {

    private final TimelineService timelines;

    TimelineController(TimelineService timelines) {
        this.timelines = timelines;
    }

    @GetMapping("/features/{featureKey}/timeline")
    Timeline timeline(@PathVariable String key, @PathVariable String featureKey) {
        return timelines.timeline(key, featureKey);
    }

    @GetMapping("/overview")
    ProjectOverview overview(@PathVariable String key) {
        return timelines.overview(key);
    }

    @GetMapping("/feature-stages")
    Map<String, Timeline.Stage> stages(@PathVariable String key) {
        return timelines.stages(key);
    }
}
