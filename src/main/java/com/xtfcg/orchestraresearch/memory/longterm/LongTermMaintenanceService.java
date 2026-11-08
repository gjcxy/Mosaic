package com.xtfcg.orchestraresearch.memory.longterm;

import com.xtfcg.orchestraresearch.memory.api.shared.CleanupReport;

/** 长期记忆保留期清理。 */
public interface LongTermMaintenanceService {

    CleanupReport cleanup();
}
