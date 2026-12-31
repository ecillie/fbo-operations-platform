// The server can save neither NUL nor half of a surrogate pair. With the u flag a whole pair is one
// character, so only an unpaired half is a surrogate here.
export const SAVEABLE = /^[^\0\p{Surrogate}]*$/u;
