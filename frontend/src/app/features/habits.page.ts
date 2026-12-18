import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { InvalidationService } from '../invalidation.service';
import { Component, computed, DestroyRef, effect, inject, signal, TemplateRef, untracked, ViewContainerRef } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { MatButtonModule } from '@angular/material/button';
import { MatCheckboxModule } from '@angular/material/checkbox';
import { MatDialog, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { confirmWithDialog } from './confirm-dialog.component';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIconModule } from '@angular/material/icon';
import { MatInputModule } from '@angular/material/input';
import { MatMenuModule } from '@angular/material/menu';
import { MatProgressBarModule } from '@angular/material/progress-bar';
import { MatSelectModule } from '@angular/material/select';
import { firstValueFrom, forkJoin, Observable } from 'rxjs';
import { RouterLink } from '@angular/router';
import { Api, Habit, HabitLog, HabitTemplate } from '../api';
import { WorkspaceService } from '../workspace.service';
import { HabitPreferences } from './habit-preferences.component';
import { HabitEmojiPicker } from './habit-emoji-picker.component';

@Component({
  imports: [
    FormsModule, RouterLink, HabitPreferences, MatButtonModule, MatCheckboxModule, MatDialogModule,
    MatFormFieldModule, MatIconModule, MatInputModule, MatMenuModule, MatProgressBarModule, MatSelectModule,
  ],
  templateUrl: './habits.page.html',
  styleUrl: './habits.page.scss',
})
export class HabitsPage {
  private readonly dialog = inject(MatDialog);
  private readonly viewContainer = inject(ViewContainerRef);
  private editorDialog?: MatDialogRef<unknown>;
  private detailsDialog?: MatDialogRef<unknown>;
  private emojiDialog?: MatDialogRef<HabitEmojiPicker, string>;
  private templatesDialog?: MatDialogRef<unknown>;
  readonly templates = signal<HabitTemplate[]>([]);
  readonly templateQuery = signal('');
  readonly templateCategory = signal('');
  readonly templatesLoading = signal(false);
  readonly templatesError = signal(false);
  readonly templateCategories = computed(() => [...new Set(this.templates().map(item => item.category))]);
  readonly visibleTemplates = computed(() => {
    const query = this.templateQuery().trim().toLowerCase();
    const category = this.templateCategory();
    return this.templates().filter(item =>
      (!category || item.category === category) &&
      [item.name, item.nameId, item.category].some(value => value.toLowerCase().includes(query)));
  });
  readonly editorOpen = signal(false);
  showArchived=signal(false);
  habits=signal<Habit[]>([]); details=signal<Record<string,{streak:number;logs:HabitLog[]}>>({});
  loading=signal(false); busy=signal(false); ready=signal(false); error=signal(''); message=signal('');
  readonly emoji = signal('');
  dailyTargetMinutes:number|null=null;
  tracked=signal<Record<string,number>>({});
  name=''; color='#7561d8'; frequency:Habit['frequency']='DAILY'; weekdays:number[]=[]; editing:Habit|null=null;
  readonly days=['Monday','Tuesday','Wednesday','Thursday','Friday','Saturday','Sunday'];
  date=this.localDate(new Date()); private generation=0;
  constructor(public api:Api,public workspace:WorkspaceService, invalidation:InvalidationService){
    invalidation.invalidated.pipe(takeUntilDestroyed()).subscribe(()=>{if(!this.busy())void this.load();});
    inject(DestroyRef).onDestroy(() => this.closeDialogs());
    effect(()=>{this.workspace.accountId();untracked(()=>{this.closeDialogs();this.resetEditor();this.habits.set([]);void this.load();});});}
  private localDate(d:Date){return `${d.getFullYear()}-${String(d.getMonth()+1).padStart(2,'0')}-${String(d.getDate()).padStart(2,'0')}`;}
  today(){return this.localDate(new Date());}
  scheduled(habit:Habit){
    const weekday=new Date(`${this.date}T12:00:00`).getDay()||7;
    return habit.frequency==='DAILY'||(habit.weekdays?.split(',').includes(String(weekday))??false);
  }
  scheduledProgress(){
    const scheduled=this.habits().filter(habit=>!habit.archived&&this.scheduled(habit));
    return {total:scheduled.length,done:scheduled.filter(habit=>habit.dailyTargetMinutes ? (this.tracked()[habit.id]??0)>=habit.dailyTargetMinutes*60 : this.completed(habit)).length};
  }
  dailyPercentage(habit:Habit){return Math.min(100,100*(this.tracked()[habit.id]??0)/((habit.dailyTargetMinutes??1)*60));}
  formatDuration(seconds:number){
    const minutes=Math.floor(seconds/60);
    return minutes ? `${minutes}m ${seconds%60}s` : `${seconds}s`;
  }
  hasArchived(){return this.habits().some(habit=>habit.archived);}
  visibleHabits(){
    const order=(habit:Habit)=>habit.archived?2:this.scheduled(habit)?0:1;
    return this.habits().filter(habit=>!habit.archived||this.showArchived()).sort((a,b)=>order(a)-order(b));
  }
  fromDate(){const d=new Date(`${this.date}T12:00:00`);d.setDate(d.getDate()-30);return this.localDate(d);}
  private current(id:string|undefined,generation:number){return id===this.workspace.accountId()&&generation===this.generation;}
  canChange(){return !!this.workspace.accountId()&&this.api.online()&&this.ready()&&!this.busy()&&!this.loading();}
  private owns(h:Habit){return this.habits().some(v=>v.id===h.id);}
  async load(){
    this.date=this.today();
    const id=this.workspace.accountId(),generation=++this.generation,date=this.date,from=this.fromDate();
    this.details.set({});this.tracked.set({});this.ready.set(false);this.loading.set(false);this.busy.set(false);this.error.set('');
    if(!id||!this.api.online())return;
    this.loading.set(true);
    try{
      const {habits,progress}=await firstValueFrom(forkJoin({habits:this.api.habits(),progress:this.api.habitDailyProgress(date)}));if(!this.current(id,generation))return;
      this.tracked.set(Object.fromEntries(progress.map(item=>[item.habitId,item.trackedSeconds])));
      this.habits.set(habits);
      await Promise.all(this.habits().map(async h=>{const [streak,logs]=await Promise.all([firstValueFrom(this.api.habitStreak(h.id,date)),firstValueFrom(this.api.habitLogs(h.id,from,date))]);if(this.current(id,generation))this.details.update(v=>({...v,[h.id]:{streak:streak.current,logs}}));}));
      if(this.current(id,generation))this.ready.set(true);
    }catch{if(this.current(id,generation))this.error.set('Could not load habits or logs. Refresh to retry.');}
    finally{if(this.current(id,generation))this.loading.set(false);}
  }
  resetEditor(){this.editing=null;this.emoji.set('');this.dailyTargetMinutes=null;this.name='';this.color='#7561d8';this.frequency='DAILY';this.weekdays=[];}
  edit(h:Habit){if(!this.canChange()||!this.owns(h))return;this.editing=h;this.name=h.name;this.emoji.set(h.emoji??'');this.dailyTargetMinutes=h.dailyTargetMinutes??null;this.color=h.color||'#7561d8';this.frequency=h.frequency;this.weekdays=h.weekdays?.split(',').map(Number)||[];}
  openEditor(editor: TemplateRef<unknown>, habit?: Habit) {
    if (!this.canChange() || this.editorDialog || (habit && !this.owns(habit))) return;
    this.resetEditor();
    this.error.set('');
    if (habit) this.edit(habit);
    const dialog = this.dialog.open(editor, { viewContainerRef: this.viewContainer, width: '560px' });
    this.editorDialog = dialog;
    this.editorOpen.set(true);
    dialog.afterClosed().subscribe(() => {
      if (this.editorDialog === dialog) {
        this.editorDialog = undefined;
        this.editorOpen.set(false);
      }
    });
  }

  openTemplates(table: TemplateRef<unknown>, editor: TemplateRef<unknown>) {
    if (this.templatesDialog || !this.canChange()) return;
    const dialog = this.dialog.open(table, { viewContainerRef: this.viewContainer, width: '640px' });
    this.templatesDialog = dialog;
    this.templateQuery.set('');
    this.templateCategory.set('');
    this.templates.set([]);
    void this.loadTemplates();
    dialog.afterClosed().subscribe((template: HabitTemplate | undefined) => {
      if (this.templatesDialog !== dialog) return;
      this.templatesDialog = undefined;
      if (!template || !this.canChange()) return;
      this.openEditor(editor);
      this.name = template.name;
      this.emoji.set(template.emoji);
      this.dailyTargetMinutes = template.dailyTargetMinutes;
      this.frequency = template.frequency;
      this.weekdays = template.weekdays?.split(',').map(Number) ?? [];
    });
  }

  async loadTemplates() {
    const dialog = this.templatesDialog;
    if (!dialog) return;
    this.templatesLoading.set(true);
    this.templatesError.set(false);
    try {
      const templates = await firstValueFrom(this.api.habitTemplates());
      if (this.templatesDialog === dialog) this.templates.set(templates);
    } catch {
      if (this.templatesDialog === dialog) this.templatesError.set(true);
    } finally {
      if (this.templatesDialog === dialog) this.templatesLoading.set(false);
    }
  }

  openDetails(habit: Habit, details: TemplateRef<unknown>) {
    if (this.detailsDialog) return;
    this.detailsDialog = this.dialog.open(details, { data: habit, viewContainerRef: this.viewContainer, width: '600px', autoFocus: 'dialog' });
    const dialog = this.detailsDialog;
    dialog.afterClosed().subscribe(() => {
      if (this.detailsDialog === dialog) this.detailsDialog = undefined;
    });
  }

  chooseEmoji() {
    const editor = this.editorDialog;
    if (!editor || !this.canChange() || this.emojiDialog) return;
    const dialog = this.dialog.open(HabitEmojiPicker, { data: this.emoji(), width: '620px' });
    this.emojiDialog = dialog;
    dialog.afterClosed().subscribe(emoji => {
      if (this.emojiDialog !== dialog) return;
      this.emojiDialog = undefined;
      if (emoji !== undefined && this.editorDialog === editor) this.emoji.set(emoji);
    });
  }

  private closeDialogs() {
    this.emojiDialog?.close();
    this.templatesDialog?.close();
    this.detailsDialog?.close();
    this.editorDialog?.close();
    this.emojiDialog = undefined;
    this.templatesDialog = undefined;
    this.detailsDialog = undefined;
    this.editorDialog = undefined;
    this.editorOpen.set(false);
  }

  closeEditor() {
    if (!this.busy()) this.editorDialog?.close();
  }

  selectDay(day:number,checked:boolean){this.weekdays=checked?[...new Set([...this.weekdays,day])].sort():this.weekdays.filter(v=>v!==day);}
  templateSchedule(template: HabitTemplate) {
    return template.weekdays?.split(',').map(day => this.days[Number(day) - 1].slice(0, 3)).join(', ') ?? 'Every day';
  }
  schedule(h:Habit){return h.frequency==='DAILY'?'Daily':(h.weekdays||'').split(',').map(d=>this.days[Number(d)-1]).join(', ');}
  completed(h:Habit){return this.details()[h.id]?.logs.some(log=>log.date===this.date)||false;}
  async save(){
    const name=this.name.trim(),h=this.editing;
    if(!this.canChange()||(h&&!this.owns(h)))return;
    if(!name||name.length>200||!/^#[0-9a-f]{6}$/i.test(this.color)||!['DAILY','WEEKLY'].includes(this.frequency)||(this.frequency==='WEEKLY'&&(!this.weekdays.length||this.weekdays.some(d=>!Number.isInteger(d)||d<1||d>7)))){this.error.set('Enter a name, valid color, and at least one weekday for a weekly habit.');return;}
    const target=this.dailyTargetMinutes;
    if(target!==null&&(!Number.isInteger(target)||target<1||target>1440)){
      this.error.set('Enter a daily goal between 1 and 1,440 minutes.');return;
    }
    const value={name,emoji:this.emoji(),dailyTargetMinutes:target??0,color:this.color,frequency:this.frequency,weekdays:this.frequency==='DAILY'?null:[...new Set(this.weekdays)].sort().join(',')};
    await this.mutate(()=>h?this.api.updateHabit({...h,...value}):this.api.createHabit({...value,archived:false}),true);
  }
  async archive(h:Habit){if(!this.owns(h)||h.archived)return;await this.mutate(()=>this.api.archiveHabit(h));}
  async remove(h:Habit){if(!this.canChange()||!this.owns(h)||!(await confirmWithDialog(this.dialog,{title:'Delete habit',message:`Delete habit “${h.name}” and its history? This cannot be undone.`,confirmLabel:'Delete',danger:true})))return;await this.mutate(()=>this.api.deleteHabit(h),this.editing?.id===h.id);}
  private async mutate(action:()=>Observable<unknown>,reset=false){
    if(!this.canChange())return;const id=this.workspace.accountId(),generation=this.generation;
    const editor = this.editorDialog;
    if (editor) editor.disableClose = true;
    this.busy.set(true);this.error.set('');this.message.set('');
    try{await firstValueFrom(action());if(!this.current(id,generation))return;if(reset){this.editorDialog?.close();this.resetEditor();}this.message.set('Habit saved.');await this.load();}
    catch(e){if(this.current(id,generation)){this.error.set((e as {status?:number}).status===409?'Habit changed elsewhere. Refresh before saving again. Your edits are retained.':'Habit change failed. Your edits are retained. Refresh before retrying.');this.ready.set(false);}}
    finally{
      if (editor) editor.disableClose = false;
      if(this.current(id,generation))this.busy.set(false);
    }
  }
}
