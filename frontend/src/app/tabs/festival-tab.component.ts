import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, Component, DestroyRef, DoCheck, Input, inject } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { Observable, forkJoin } from 'rxjs';
import { PersonComponent } from '../components/person.component';
import { FestivalAdministrative, FestivalEdition, FestivalParticipant, StockItem, StockItemPayload } from '../models/planning.models';
import { AppStateService } from '../services/app-state.service';
import { NavService } from '../services/nav.service';
import { PlanningApiService } from '../services/planning-api.service';
import { UndoService } from '../services/undo.service';
import { screenRefresh } from '../utils/screen-refresh';

type FestivalSection = 'participants' | 'stocks' | 'administrative';
type PersonDraft = Omit<FestivalParticipant, 'id'>;
type AdminDraft = Omit<FestivalAdministrative, 'id'>;

@Component({
  selector: 'section[app-festival-tab]',
  standalone: true,
  changeDetection: ChangeDetectionStrategy.Eager,
  imports: [CommonModule, FormsModule, PersonComponent],
  templateUrl: './festival-tab.component.html'
})
export class FestivalTabComponent implements DoCheck {
  @Input({ required: true }) section!: FestivalSection;
  readonly state = inject(AppStateService);
  readonly nav = inject(NavService);
  private readonly api = inject(PlanningApiService);
  private readonly destroy = inject(DestroyRef);

  edition?: FestivalEdition;
  stock: StockItem[] = [];
  entries: FestivalAdministrative[] = [];
  locations: string[] = [];
  units: string[] = [];
  loading = false;
  failed = false;
  loaded = false;
  saving = false;
  editing = false;
  id?: number;
  person: PersonDraft = this.emptyPerson();
  item: StockItemPayload = this.emptyStock();
  record: AdminDraft = this.emptyAdmin();

  private key?: string;
  private request = 0;
  private visit = 0;

  constructor() {
    screenRefresh.pipe(takeUntilDestroyed()).subscribe(() => this.reload());
    inject(UndoService).undone.pipe(takeUntilDestroyed()).subscribe(() => this.reload());
  }

  get canEdit(): boolean {
    return this.state.isBureau && !this.state.readOnlyBlocked && !this.state.readOnlyView
      && this.loaded && (this.section !== 'participants' || this.edition?.editable === true);
  }

  get existingMemberUnavailable(): boolean {
    return this.person.memberId != null && !this.edition?.members.some((member) => member.id === this.person.memberId);
  }

  private get seasonId(): number | undefined {
    return this.state.selectedSeasonId ?? this.state.season?.id;
  }

  ngDoCheck(): void {
    const user = this.state.me;
    const accessible = user && this.state.festivalEnabled && !this.state.accountLeft
      && (this.section !== 'administrative' || this.state.isBureau)
      && (this.section !== 'participants' || this.seasonId != null);
    const key = accessible ? JSON.stringify([user.username, this.state.isBureau, user.viewAsUser,
      this.section, this.section === 'participants' ? this.seasonId : null]) : undefined;
    if (key === this.key) return;
    this.key = key;
    this.visit++;
    this.request++;
    this.loading = this.loaded = this.failed = this.saving = false;
    this.edition = undefined;
    this.stock = [];
    this.entries = [];
    this.locations = [];
    this.units = [];
    this.cancel();
    this.reload();
  }

  reload(): void {
    if (!this.key || this.saving) return;
    const request = ++this.request;
    this.loading = true;
    this.failed = false;
    const show = <T>(source: Observable<T>, apply: (data: T) => void) => {
      source.pipe(takeUntilDestroyed(this.destroy)).subscribe({
        next: (data) => {
          if (request !== this.request) return;
          apply(data);
          this.loaded = true;
          this.loading = false;
        },
        error: (e: HttpErrorResponse) => {
          if (request !== this.request) return;
          this.loading = false;
          this.failed = true;
          this.state.onReadError(e);
        }
      });
    };
    const season = this.seasonId;
    if (this.section === 'participants' && season != null) {
      show(this.api.festivalParticipants(season), (edition) => { this.edition = edition; });
    } else if (this.section === 'stocks') {
      show(forkJoin({ stock: this.api.festivalStocks(), locations: this.api.getStockReferences('locations'),
        units: this.api.getStockReferences('units') }), ({ stock, locations, units }) => {
        this.stock = stock;
        this.locations = locations;
        this.units = units;
      });
    } else if (this.section === 'administrative') {
      show(this.api.festivalAdministrative(), (entries) => { this.entries = entries; });
    }
  }

  openPerson(entry?: FestivalParticipant): void {
    this.open(entry?.id);
    this.person = entry ? { ...entry } : this.emptyPerson();
  }

  openStock(entry?: StockItem): void {
    this.open(entry?.id);
    this.item = entry ? { ...entry } : this.emptyStock();
  }

  openAdministrative(entry?: FestivalAdministrative): void {
    this.open(entry?.id);
    this.record = entry ? { ...entry } : this.emptyAdmin();
  }

  private open(id?: number): void {
    this.id = id;
    this.editing = true;
  }

  cancel(): void {
    this.editing = false;
    this.id = undefined;
    this.person = this.emptyPerson();
    this.item = this.emptyStock();
    this.record = this.emptyAdmin();
  }

  save(): void {
    if (!this.canEdit || this.saving) return;
    const season = this.edition?.seasonId;
    if (this.section === 'participants' && season != null) {
      this.write(this.api.saveFestivalParticipant(season, this.person, this.id));
    } else if (this.section === 'stocks') {
      this.write(this.api.saveFestivalStock(this.item, this.id));
    } else if (this.section === 'administrative') {
      this.write(this.api.saveFestivalAdministrative(this.record, this.id));
    }
  }

  remove(id: number, name: string): void {
    if (!this.canEdit || this.saving || !window.confirm(`Retirer « ${name} » de cet espace ?`)) return;
    this.write(this.api.deleteFestivalRow(this.section, id, this.edition?.seasonId), 'Élément retiré');
  }

  readonly trackById = (_index: number, item: { id: number }): number => item.id;

  private write(source: Observable<unknown>, message = 'Enregistré'): void {
    const visit = this.visit;
    this.saving = true;
    source.pipe(takeUntilDestroyed(this.destroy)).subscribe({
      next: () => {
        if (visit !== this.visit) return;
        this.saving = false;
        this.cancel();
        this.state.showToast(message);
        this.reload();
      },
      error: (e: HttpErrorResponse) => {
        if (visit !== this.visit) return;
        this.saving = false;
        this.state.onWriteError(e);
      }
    });
  }

  private emptyPerson(): PersonDraft {
    return { memberId: null, name: '', organization: '', role: '' };
  }

  private emptyStock(): StockItemPayload {
    return { name: '', category: '', quantity: 0, unit: 'unités', location: '', notes: '' };
  }

  private emptyAdmin(): AdminDraft {
    return { name: '', contact: '', notes: '' };
  }
}
