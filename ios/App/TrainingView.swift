import SwiftUI

struct TrainingView: View {
    @EnvironmentObject private var session:SessionStore
    @StateObject private var store = TrainingStore()
    @State private var add = false
    @State private var guide = false
    private var uid:String { session.isLocal ? "local" : session.uid ?? "" }
    var body:some View {
        Group {
            if !uid.isEmpty && (session.isTrainer || session.isOwner) {
                ScrollView {
                    LazyVStack(alignment:.leading,spacing:14) {
                        KXCard {
                            VStack(alignment:.leading,spacing:12) {
                                Text("Тест для ученика").font(.title2.bold())
                                Text("100 вариантов · 20 вопросов\n10 простых, 7 средних и 3 с письменным ответом").foregroundStyle(.secondary)
                                KXPrimaryButton(title:"Добавить ученика",icon:"person.badge.plus") { add = true }
                                Button("Материалы наставника") { guide = true }
                            }
                        }
                        if !store.warning.isEmpty {
                            KXErrorText(text:store.warning)
                            Button("Повторить") { store.start(uid:uid) }
                        }
                        if store.records.isEmpty {
                            Text("Здесь сохраняются ученики, незавершённые тесты и результаты. Для каждого дня создай отдельную запись.").foregroundStyle(.secondary)
                        }
                        ForEach(store.records) { row in
                            NavigationLink {
                                LessonDetail(store:store,id:row.id)
                            } label: {
                                KXCard {
                                    VStack(alignment:.leading,spacing:6) {
                                        Text(row.student).font(.headline)
                                        Text("\(row.day) · \(row.time) · \(row.cycle) · \(row.warehouse)").foregroundStyle(.secondary).font(.subheadline)
                                        Text(row.summary).foregroundStyle(Color.kxGreen)
                                        if row.pending { Text("Ожидает отправки").font(.caption).foregroundStyle(.orange) }
                                    }
                                }
                            }.buttonStyle(.plain)
                        }
                    }.padding(16)
                }.refreshable { store.start(uid:uid) }
                .sheet(isPresented:$add) { TrainingEditor(store:store,original:nil,trainer:trainerName) }
                .sheet(isPresented:$guide) { TrainingGuide(store:store) }
            } else { Text("Нет доступа к разделу Školitel") }
        }
        .navigationTitle("Školitel").navigationBarTitleDisplayMode(.inline).kxPageBackground()
        .onChange(of:uid,initial:true) { _, value in
            if !value.isEmpty && (session.isTrainer || session.isOwner) { store.start(uid:value) }
        }
        .onChange(of:session.isTrainer) { _, allowed in
            if !allowed && !session.isOwner { store.close() }
        }
        .onDisappear { if !session.isTrainer && !session.isOwner { store.close() } }
    }
    private var trainerName:String {
        if let p = session.profile { return p.firstName + " " + p.lastName }
        return KeychainStore.read(service:"cz.courierledger.ios.trainer",account:uid) ?? ""
    }
}

private struct TrainingEditor:View {
    @ObservedObject var store:TrainingStore
    let original:TrainingRecord?
    let trainer:String
    var deleting = false
    @Environment(\.dismiss) private var dismiss
    @State private var row = TrainingRecord()
    @State private var reason = ""
    @State private var error = ""
    @State private var busy = false
    var body:some View {
        NavigationStack {
            Form {
                if deleting {
                    Text("\(row.student) · \(row.day)")
                    Text("Карточка и подробные ответы исчезнут с телефона.")
                } else {
                    Section("Обучение") {
                        TextField("Имя и фамилия ученика",text:$row.student).textInputAutocapitalization(.words)
                        TextField("Твои имя и фамилия",text:$row.trainer).textInputAutocapitalization(.words)
                        DatePicker("Начало",selection:$row.date).environment(\.timeZone,TeamDate.prague.timeZone)
                        HStack {
                            TextField("Склад",text:$row.warehouse)
                            Menu("Выбрать") {
                                ForEach(Warehouse.allCases) { wh in Button(wh.rawValue) { row.warehouse = wh.rawValue } }
                            }
                        }
                        Picker("Тип",selection:$row.cycle) { Text("OT").tag("OT"); Text("REG").tag("REG") }.pickerStyle(.segmented)
                        Stepper("Колец вместе · \(row.rounds)",value:$row.rounds,in:0...99)
                    }
                }
                if original != nil {
                    TextField(deleting ? "Причина удаления" : "Причина изменения",text:$reason,axis:.vertical).lineLimit(2...5)
                }
                if !store.local { Text("Данные обучения и итоговый балл увидит владелец KurierX. Тексты ответов остаются на этом телефоне.").font(.caption) }
                KXErrorText(text:error)
                if deleting { Button("Удалить",role:.destructive) { save() } }
                else { Button("Сохранить") { save() } }
            }.disabled(busy)
            .navigationTitle(deleting ? "Удалить запись?" : original == nil ? "Добавить ученика" : "Изменить данные")
            .navigationBarTitleDisplayMode(.inline).toolbar { Button("Закрыть") { dismiss() } }
            .onAppear { if let original { row = original } else { row.trainer = trainer } }
        }
    }
    private func save() {
        busy = true
        row.trainer = row.trainer.trimmingCharacters(in:.whitespacesAndNewlines)
        row.student = row.student.trimmingCharacters(in:.whitespacesAndNewlines)
        row.warehouse = row.warehouse.trimmingCharacters(in:.whitespacesAndNewlines)
        Task {
            defer { busy = false }
            do {
                if let original { try await store.change(original,to:deleting ? nil : row,reason:reason) }
                else { try store.create(row) }
                if !deleting { KeychainStore.save(row.trainer,service:"cz.courierledger.ios.trainer",account:store.account) }
                dismiss()
            } catch { self.error = error.localizedDescription }
        }
    }
}

private struct LessonDetail:View {
    @ObservedObject var store:TrainingStore
    let id:String
    @EnvironmentObject private var session:SessionStore
    @Environment(\.dismiss) private var dismiss
    @State private var editing = false
    @State private var deleting = false
    @State private var pin = false
    @State private var exam = false
    @State private var beginAfterDismiss = false
    @State private var message = ""
    var body:some View {
        ScrollView {
            if let row = store.rows[id], session.isTrainer || session.isOwner {
                VStack(alignment:.leading,spacing:16) {
                    KXCard {
                        VStack(alignment:.leading,spacing:10) {
                            Text(row.student).font(.title2.bold())
                            Text("\(row.day) · \(row.time) · \(row.warehouse)")
                            Text("\(row.cycle) · Колец \(row.rounds)")
                            Text("Školitel · \(row.trainer)").foregroundStyle(.secondary)
                            if row.pending {
                                Button("Ожидает отправки · Повторить") { store.start(uid:store.account) }
                            } else {
                                Button("Изменить данные") { deleting = false; editing = true }
                                Button("Удалить запись",role:.destructive) { deleting = true; editing = true }
                            }
                        }
                    }
                    Text(row.summary).font(.title2.bold()).foregroundStyle(Color.kxGreen)
                    if row.score == nil {
                        Text("Введи PIN и передай телефон ученику. Для выхода из теста верни телефон себе и снова введи PIN.")
                        KXPrimaryButton(title:row.variant == nil ? "Сгенерировать тест" : "Продолжить тест") { pin = true }
                    } else { TrainingResult(row:row) }
                    KXErrorText(text:message)
                }
                .padding(16)
                .sheet(isPresented:$editing) { TrainingEditor(store:store,original:row,trainer:row.trainer,deleting:deleting) }
            } else { Text("Запись изменилась или недоступна.").padding() }
        }
        .navigationTitle("Карточка обучения").navigationBarTitleDisplayMode(.inline).kxPageBackground()
        .onChange(of:store.rows[id] == nil) { _, missing in if missing && !exam { dismiss() } }
        .sheet(isPresented:$pin,onDismiss:{
            if beginAfterDismiss {
                beginAfterDismiss = false
                exam = true
            }
        }) {
            ExamPIN(creatingAllowed:true) {
                pin = false
                do {
                    try store.begin(id)
                    UserDefaults.standard.set(true,forKey:"kxExam")
                    beginAfterDismiss = true
                } catch { message = error.localizedDescription }
            }
        }
        .fullScreenCover(isPresented:$exam) {
            TrainingExam(store:store,id:id)
        }
    }
}

private struct TrainingResult:View {
    let row:TrainingRecord
    var body:some View {
        if let variant = row.variant, row.progress == 20 {
            let questions = TrainingQuestions.variant(variant)
            ForEach(0..<3,id:\.self) { part in
                let indices = part == 0 ? 0..<10 : part == 1 ? 10..<17 : 17..<20
                let count = indices.filter { questions[$0].correct(row.answers[$0]) }.count
                Text(["Základ","V praxi","Vlastní odpověď"][part] + " · \(count)/\(indices.count)")
            }
            ForEach(questions.indices,id:\.self) { index in
                if !questions[index].correct(row.answers[index]) {
                    KXCard {
                        VStack(alignment:.leading,spacing:8) {
                            Text("\(index+1). \(questions[index].prompt)").bold()
                            Text("Ответ · " + row.answers[index]).foregroundStyle(.orange)
                            Text("Пример · " + questions[index].example).foregroundStyle(Color.kxGreen)
                        }
                    }
                }
            }
        } else { Text("Подробные ответы доступны на том телефоне, где пройден тест.") }
    }
}

private struct ExamPIN:View {
    let creatingAllowed:Bool
    let verified:() -> Void
    @EnvironmentObject private var developer:DeveloperAccess
    @Environment(\.dismiss) private var dismiss
    @State private var pin = ""
    @State private var confirm = ""
    @State private var error = ""
    @AppStorage("kxPINTries") private var tries = 0
    @AppStorage("kxPINRetry") private var retry = 0.0
    var body:some View {
        VStack(spacing:16) {
            Text("Školitel").font(.title.bold())
            if creatingAllowed && !developer.hasPIN {
                Text("Создай PIN из 6 цифр. Он также открывает расширенный режим.")
                KXSecureInput(title:"Новый PIN",text:$pin)
                KXSecureInput(title:"Повтори PIN",text:$confirm)
            } else { KXSecureInput(title:"PIN",text:$pin) }
            KXErrorText(text:error)
            KXPrimaryButton(title:"Продолжить",disabled:pin.isEmpty) { verify() }
            Button("Отмена") { dismiss() }
        }.padding(20).presentationDetents([.medium,.large])
    }
    private func verify() {
        let now = Date().timeIntervalSince1970
        guard now >= retry else { error = "Повтори через \(Int(ceil(retry - now))) с"; return }
        if !developer.hasPIN && creatingAllowed {
            guard pin.count == 6, pin.allSatisfy(\.isNumber), pin == confirm, developer.createPIN(pin,repeat:confirm), developer.hasPIN else {
                error = "Проверь PIN и повтори ввод."; return
            }
        } else if !developer.verify(pin) {
            tries += 1
            if tries >= 5 { retry = now + 30 }
            error = developer.errorMessage; pin = ""; return
        }
        developer.lock()
        tries = 0; retry = 0
        verified()
    }
}

private struct TrainingExam:View {
    @ObservedObject var store:TrainingStore
    let id:String
    @EnvironmentObject private var session:SessionStore
    @Environment(\.dismiss) private var dismiss
    @State private var pin = false
    @State private var submit = false
    @State private var index = 0
    @State private var message = ""
    var body:some View {
        VStack(spacing:16) {
            HStack {
                Text("Čeština A2").font(.headline)
                Spacer()
                Button("Předat školiteli") { pin = true }
            }
            if let record = store.rows[id], let variant = record.variant {
                if let score = record.score {
                    Spacer()
                    Text("\(score) / 20").font(.system(size:48,weight:.black))
                    Text("\(score * 5) %").font(.title.bold()).foregroundStyle(Color.kxGreen)
                    Text("Děkujeme. Vraťte telefon školiteli.")
                    Spacer()
                } else {
                    Text("Varianta \(variant) · \(index+1) / 20").font(.title2.bold())
                    ProgressView(value:Double(record.progress),total:20)
                    ScrollView {
                        let questions = TrainingQuestions.variant(variant)
                        if questions.indices.contains(index) { question(questions[index],record) }
                    }.id(index)
                    KXErrorText(text:message)
                    HStack {
                        Button("Zpět") { index -= 1 }.disabled(index == 0)
                        Spacer()
                        if index < 19 { Button("Další") { index += 1 }.buttonStyle(.borderedProminent) }
                        else if record.progress == 20 { Button("Odevzdat") { submit = true }.buttonStyle(.borderedProminent) }
                        else { Button("Doplnit odpovědi") { index = missing(record) } }
                    }
                }
            } else { Text("Vraťte telefon školiteli."); Spacer() }
        }
        .padding(20).kxPageBackground().interactiveDismissDisabled()
        .onAppear { if let item = store.rows[id] { index = missing(item) } }
        .sheet(isPresented:$pin,onDismiss:{
            if !UserDefaults.standard.bool(forKey:"kxExam") { dismiss() }
        }) {
            ExamPIN(creatingAllowed:false) {
                UserDefaults.standard.removeObject(forKey:"kxExam")
                pin = false
            }
        }
        .onDisappear { if UserDefaults.standard.bool(forKey:"kxExam") { session.locked = true } }
        .alert("Odevzdat test?",isPresented:$submit) {
            Button("Odevzdat") {
                do { try store.submit(id) } catch { message = error.localizedDescription }
            }
            Button("Zpět",role:.cancel) {}
        } message: { Text("Po odevzdání už nemůžete změnit odpovědi.") }
    }
    private func missing(_ item:TrainingRecord) -> Int {
        item.answers.firstIndex(where:{ $0.trimmingCharacters(in:.whitespacesAndNewlines).isEmpty }) ?? 19
    }
    private func question(_ item:TrainingQuestion,_ row:TrainingRecord) -> some View {
        let position = index
        let answer = Binding<String>(get:{ store.rows[id]?.answers[position] ?? row.answers[position] },set:{ value in
            do { try store.answer(id,index:position,text:value) } catch { message = "Nepodařilo se uložit odpověď." }
        })
        return VStack(alignment:.leading,spacing:16) {
            Text(item.prompt).font(.title3.bold())
            if item.choices.isEmpty {
                Text("Odpovězte krátce česky. Můžete psát bez háčků a čárek.").foregroundStyle(.secondary)
                TextField("Vaše odpověď",text:answer,axis:.vertical).lineLimit(2...5).textFieldStyle(.roundedBorder)
                    .autocorrectionDisabled()
            }
            ForEach(item.choices,id:\.self) { choice in
                Button { answer.wrappedValue = choice } label: {
                    HStack {
                        Image(systemName:answer.wrappedValue == choice ? "checkmark.circle.fill" : "circle")
                        Text(choice).multilineTextAlignment(.leading).foregroundStyle(Color.white)
                        Spacer()
                    }.padding().background(Color.kxSurface2,in:RoundedRectangle(cornerRadius:14))
                }
            }
        }.frame(maxWidth:.infinity,alignment:.leading)
    }
}

private struct TrainingGuide:View {
    @ObservedObject var store:TrainingStore
    @State private var links = TrainingLinks()
    @State private var message = ""
    @Environment(\.dismiss) private var dismiss
    var body:some View {
        NavigationStack {
            Form {
                Section("Материалы наставника") {
                    if !store.links.notes.isEmpty { Text(store.links.notes) }
                    if let url = TrainingLinks.https(store.links.form) { Link("Открыть анкету",destination:url) }
                    if let url = TrainingLinks.https(store.links.guide) { Link("Открыть инструкцию",destination:url) }
                    if store.canEditLinks {
                        DisclosureGroup("Настроить материалы") {
                            TextField("Google Форма · https://",text:$links.form).textInputAutocapitalization(.never).keyboardType(.URL)
                            TextField("Инструкция · https://",text:$links.guide).textInputAutocapitalization(.never).keyboardType(.URL)
                            TextField("Что заполнить в форме",text:$links.notes,axis:.vertical)
                            Button("Сохранить") {
                                Task {
                                    do { try await store.updateLinks(links); message = "Сохранено" }
                                    catch { message = error.localizedDescription }
                                }
                            }
                            Text(message)
                        }
                    }
                }
                ForEach(teamTrainingGuide,id:\.self) { item in Section { Text(item) } }
            }.navigationTitle("Školitel").toolbar { Button("Закрыть") { dismiss() } }
            .onAppear { links = store.links }
        }
    }
}
