import { screen } from '@testing-library/react';
import { describe, expect, it } from 'vitest';

import type { Schemas } from '../../api';
import { findAxeViolations } from '../../shared/testing/axe';
import { renderThemed } from '../../shared/testing/render';
import { type ExampleVisit, onRampVisit, visitDetailResponse } from '../../shared/testing/visits';
import { VisitDetails } from './VisitDetails';

function renderVisit(
  changes: Partial<ExampleVisit> = {},
  detail: Partial<Schemas['AircraftVisitDetail']> = {},
) {
  const { data } = visitDetailResponse({ ...onRampVisit, ...changes });
  return renderThemed(<VisitDetails detail={{ ...data, ...detail }} timeZone="America/New_York" />);
}

// The text of the value listed under a label.
function value(label: string) {
  const term = screen.getAllByRole('term').find((candidate) => candidate.textContent === label);
  return term?.nextElementSibling?.textContent;
}

describe('VisitDetails', () => {
  it('shows the visit with its times in airport time and passes the axe check', async () => {
    const { container } = renderVisit({ notes: 'Crew of two' });

    expect(value('Status')).toBe('On ramp');
    expect(value('Aircraft')).toBe('N172SP');
    expect(value('Model')).toBe('Cessna 172 Skyhawk');
    expect(value('Category')).toBe('PISTON');
    expect(value('Operation type')).toBe('GENERAL_AVIATION');
    expect(value('Fuel type')).toBe('AVGAS_100LL');
    expect(value('Spot')).toBe('A1, Stand 1');
    expect(value('Estimated arrival')).toBe('Aug 9, 2026, 10:15 EDT / 14:15Z');
    expect(value('Actual arrival')).toBe('Aug 9, 2026, 10:07 EDT / 14:07Z');
    expect(value('Estimated departure')).toBe('Aug 10, 2026, 12:00 EDT / 16:00Z');
    expect(value('Actual departure')).toBe('Not recorded');
    expect(value('Notes')).toBe('Crew of two');
    await expect(findAxeViolations(container)).resolves.toEqual([]);
  });

  it('says in words what is missing', () => {
    renderVisit({
      status: 'EXPECTED',
      parkingSpotCode: null,
      estimatedArrivalAt: null,
      actualArrivalAt: null,
      estimatedDepartureAt: null,
    });

    expect(value('Status')).toBe('Expected');
    expect(value('Spot')).toBe('No spot');
    expect(value('Estimated arrival')).toBe('Not known');
    expect(value('Actual arrival')).toBe('Not recorded');
    expect(value('Estimated departure')).toBe('Not known');
    expect(value('Actual departure')).toBe('Not recorded');
    expect(value('Notes')).toBe('None');
  });

  it.each([
    ['empty', ''],
    ['only spaces', '   '],
  ])('shows None for notes that are %s', (_, notes) => {
    renderVisit({ notes });

    expect(value('Notes')).toBe('None');
  });

  it('shows other notes as they were written', () => {
    renderVisit({ notes: '  Crew of two\nCall ahead ' });

    expect(value('Notes')).toBe('  Crew of two\nCall ahead ');
  });

  it('shows the spot a departed visit stood on', () => {
    renderVisit({ status: 'DEPARTED', actualDepartureAt: '2026-08-10T15:30:00Z' });

    expect(value('Status')).toBe('Departed');
    expect(value('Spot')).toBe('A1, Stand 1');
    expect(value('Actual departure')).toBe('Aug 10, 2026, 11:30 EDT / 15:30Z');
  });

  it('shows that a visit was cancelled', () => {
    renderVisit({ status: 'CANCELLED', parkingSpotCode: null });

    expect(value('Status')).toBe('Cancelled');
  });

  it.each([
    ['another spot', { spotCode: 'A1', spotName: 'Stand 1', areaCode: 'APRON-1' }],
    ['no spot', null],
  ])('shows the code alone when the detail names %s', (_, parking) => {
    renderVisit({ parkingSpotCode: 'B2' }, { parking });

    expect(value('Spot')).toBe('B2');
  });

  it('leaves out service requests and tasks', () => {
    renderVisit(
      {},
      {
        serviceRequests: [
          {
            serviceRequestId: '7',
            serviceTypeCode: 'FUELING',
            status: 'REQUESTED',
            fuelTypeCode: null,
            requestedQuantity: null,
            quantityUnit: null,
          },
        ],
        tasks: [
          {
            taskId: '9',
            title: 'Chock the wheels',
            status: 'PENDING',
            assignedWorkerId: null,
            serviceVehicleIdentifier: null,
          },
        ],
      },
    );

    expect(screen.queryByText(/FUELING|Chock the wheels/)).not.toBeInTheDocument();
  });
});
