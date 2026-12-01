# Stages 11 and 12: ambulance, diet, housekeeping, birth and death records

Built without a separate design review, at your request. Every choice below is a proposal you can change.

## Stage 11

**Done when:** a discharge leads to a free bed through housekeeping.

- **Housekeeping:** a database trigger raises a task whenever a bed goes to cleaning (discharge, transfer, cancelled
  admission or the bed board). Finishing the task frees the bed. Freeing the bed from the bed board still works and
  closes the task. Nurses and a new housekeeping supervisor role assign and finish tasks.
- **Diet:** one current diet per admission; a new order replaces it. Doctors and a new dietitian role order. The ward meal
  list shows food allergies and marks breakfast, lunch and dinner as delivered. Nil by mouth cannot be delivered. For a
  restricted record the instructions and allergies are withheld.
- **Ambulance:** vehicles, and requests that move requested → assigned → en route → arrived → completed, or cancelled.
  One vehicle has one active trip (database index). Caller phone and pickup address are encrypted. A request is not
  linked to a patient record. A new coordinator role, reception and administrators manage it.
- No charges are raised for ambulance or diet.

## Stage 12

**Done when:** a numbered, printable record exists.

- A record starts as a draft, optionally linked to a patient (the mother for a birth, the dead person for a death).
- **A second person registers it**, which gives the next number (`BR/2026-27/000001`, `DR/...`). No gaps: the number is
  taken in the same transaction.
- Registered records cannot change or be deleted (database triggers). A correction is a new draft that, once registered,
  gets its own number and marks the old one superseded. A draft can be edited or cancelled, never deleted.
- A person is treated as deceased once a death is registered for them, or they were discharged or left emergency as
  deceased. They cannot be booked or walk in.
- Doctors and a new medical records role draft; medical records registers.
- The printout says it is a draft, not the statutory certificate. **The fields need checking against your state's birth and
  death registration forms.**

## Not included

Ambulance tracking on a map, diet charges and kitchen stock, cleaning checklists, filing with the civil registrar.
