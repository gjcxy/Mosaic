package com.xtfcg.orchestraresearch.memory.promotion;

import com.xtfcg.orchestraresearch.memory.api.shortterm.SessionState;
import com.xtfcg.orchestraresearch.memory.api.working.TaskOutcome;
import com.xtfcg.orchestraresearch.memory.api.working.TaskState;
import com.xtfcg.orchestraresearch.memory.config.PromotionProperties;
import org.springframework.stereotype.Service;

import java.util.ArrayList;

/**
 * 默认晋升编排：开关关闭时返回空结果，否则提取 + 逐条裁决。
 */
@Service
public class DefaultPromotionService implements PromotionService {

    private final MemoryCandidateExtractor extractor;
    private final AdmissionService admissionService;
    private final PromotionProperties props;

    public DefaultPromotionService(MemoryCandidateExtractor extractor,
                                   AdmissionService admissionService,
                                   PromotionProperties props) {
        this.extractor = extractor;
        this.admissionService = admissionService;
        this.props = props;
    }

    @Override
    public PromotionResult promote(TaskOutcome outcome, TaskState taskState, SessionState session) {
        if (!props.isEnabled()) {
            return PromotionResult.builder().build();
        }
        var items = new ArrayList<PromotionResult.PromotionItem>();
        for (var candidate : extractor.extract(outcome, taskState, session)) {
            if (candidate == null) {
                continue;
            }
            items.add(PromotionResult.PromotionItem.builder()
                    .candidate(candidate)
                    .decision(admissionService.evaluate(candidate, session))
                    .build());
        }
        return PromotionResult.builder().items(items).build();
    }
}
