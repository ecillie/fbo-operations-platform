/**
 * Who changed the fields of a form since it opened. The change is the person's own when the record
 * holds what their last save sent, although its answer was lost: that save took effect.
 */
export function changeSinceOpened<Values>({
  fields,
  opened,
  unanswered,
  current,
}: {
  fields: readonly (keyof Values)[];
  // The record the form compares with.
  opened: Values;
  // What the last save sent, when its answer was lost.
  unanswered: Values | undefined;
  // The record as it is now.
  current: Values;
}): 'none' | 'own' | 'other' {
  const holds = (values: Values) => fields.every((field) => values[field] === current[field]);
  if (holds(opened)) {
    return 'none';
  }
  return unanswered && holds(unanswered) ? 'own' : 'other';
}
