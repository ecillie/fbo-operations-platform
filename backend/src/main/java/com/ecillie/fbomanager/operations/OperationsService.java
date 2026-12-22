package com.ecillie.fbomanager.operations;

import com.ecillie.fbomanager.operations.OperationsModels.OperationsDashboard;
import com.ecillie.fbomanager.shared.ActorContext;
import java.time.LocalDate;

public interface OperationsService {

	OperationsDashboard dashboard(LocalDate operatingDate, ActorContext actor);
}
