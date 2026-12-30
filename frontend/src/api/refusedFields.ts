import type { ApiFailure } from './failure';

/**
 * What a refusal says, by the server's field names. A 400 lists its fields, a broken rule names one
 * in its details, and other refusals name none, which leaves only the message.
 */
export function refusedFields({
  fieldErrors,
  details,
  message,
}: ApiFailure): { field?: string; message: string }[] {
  return fieldErrors.length
    ? fieldErrors.map((error) => ({ field: error.field, message: error.message }))
    : [details?.field ? { field: details.field, message } : { message }];
}
