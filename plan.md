# BetterCombatLibrary 후속작 설계 제안

대상은 현재 설치된 Minecraft 1.21.1, Fabric, Better Combat 2.2.5, Better Combat Extension 2.8.3이다. 아래 내용은 설치본과 기존 데이터팩의 정적 분석에 근거한다. 게임 실행 검증은 남아 있다.

## 권장 구조

Fabric 모드 하나에 편집 화면과 싱글플레이 테스트 기능을 둔다. 배포물은 기존 형식의 데이터팩으로 유지한다. 사용자가 만든 공격이 기존 모드와 리소스만 참조하면 배포받는 사람은 편집기를 설치할 필요가 없다.

기존 Python 편집기의 핵심 자산은 공격 프리셋 11개와 creation_tools/config.json의 애니메이션별 기본값이다. 기존 한손 검은 5단, 단검은 10단이며 조건에 따라 실제 사용되는 공격이 다르다. 기존 data/minecraft/weapon_attributes 파일 8개는 모두 빈 객체다. 아이템 연결을 추측해 덮어쓰지 않는다.

## 공격 정의와 적용 범위

Fabric 배포본 2.2.5 및 2.4.0(1.21.1), 3.2.2(26.3)의 WeaponRegistry.getAttributes(ItemStack)과 BetterCombatDataComponents를 비교했다. 세 버전 모두 bettercombat:preset_id에 리소스 ID를 저장한다. 해당 컨테이너가 있으면 그 속성을 반환한다. 컴포넌트가 없거나 ID를 찾지 못하면 아이템 ID의 등록값을 조회한다. 개별 지정은 아이템 기본값과 필드별로 합쳐지지 않는다. 상속이 필요하면 프리셋 JSON에 parent를 명시한다.

편집 화면은 두 영역으로 나눈다.

- 라이브러리에서 공격 순서(attacks)를 포함한 무기 프리셋을 편집한다. 새 프리셋은 실제 아이템 ID와 겹치지 않는 bettercombatlibrary:presets/...에 저장한다. 기존 ID는 유지한다. 2.2.5 로더는 아이템과 ID가 일치하는 정의를 해당 아이템 기본값으로도 등록한다.
- 프리셋의 ‘적용 무기’에서 아이템 종류별 기본값을 관리한다. 개별 스택 지정과 해제는 명령어로 처리한다. 첫 버전에는 개별 지정 UI를 넣지 않는다.

공유 프리셋 저장 시 기존 참조에도 변경이 반영될 수 있음을 표시한다. 특정 스택만 다르게 만들려면 새 ID로 복제한 뒤 지정한다. 공격 순서만 다른 무기에 옮길 때는 attacks만 복사하고 대상의 자세와 사거리 등은 유지한다. 별도 런타임 포맷을 추가하지 않는다.

## 적용 무기 화면

라이브러리의 프리셋마다 직접 연결된 무기 아이콘 몇 개와 전체 개수를 표시한다. 프리셋 생성 직후에도 ‘적용 무기 (0)’를 열 수 있다. 연결 없이 저장할 수도 있다.

1. 왼쪽에는 등록된 아이템을 표시한다. 번역된 이름이나 네임스페이스를 포함한 ID로 검색한다. 무기 판정이 없는 아이템도 선택할 수 있다. ‘손에 든 아이템 추가’는 같은 선택 동작을 사용한다.
2. 오른쪽에는 선택한 프리셋에 연결할 아이템을 모아 표시한다. 양쪽 모두 기본 ItemStack을 Minecraft의 인벤토리 렌더러로 그린다. 아이콘 위에 마우스를 올리면 이름, ID, 현재 기본 연결을 보여준다. 같은 ID는 한 번만 추가한다. 스택별 외형과 컴포넌트는 저장하지 않는다.
3. 클릭으로 여러 종류를 추가하고 제거할 수 있다. 저장 전까지 변경은 임시 상태다. 다른 프리셋에서 이동할 때는 기존 연결과 새 연결을 표시하고 확인받는다. 취소하면 파일을 바꾸지 않는다.
4. 저장 시 프리셋 본문은 한 곳에 두고 아이템마다 parent를 지정한 JSON을 출력한다. 기존 파일에 개별 속성이 있으면 자동으로 덮어쓰지 않는다. 해제는 편집기가 관리하는 단순 연결만 대상으로 한다. 다른 팩의 파일은 건드리지 않는다.

목록의 기준은 편집 중인 팩에서 해당 프리셋을 parent로 직접 참조하는 아이템 ID다. 다른 팩의 우선순위, 간접 상속, fallback, 개별 스택 지정에 따라 실제 공격은 다를 수 있다. 저장과 게임 반영 상태를 구분한다.

현재 인스턴스에는 JEI가 없다. 선택 연동 시 JEI 1.21.1의 [addGuiScreenHandler와 addGhostIngredientHandler](https://github.com/mezz/JustEnoughItems/blob/1.21.1/Common/src/api/java/mezz/jei/api/registration/IGuiHandlerRegistration.java)를 사용한다. [IGhostIngredientHandler](https://github.com/mezz/JustEnoughItems/blob/1.21.1/Common/src/api/java/mezz/jei/api/gui/handlers/IGhostIngredientHandler.java)의 드롭 영역은 오른쪽 목록 전체로 잡는다. 아이템만 받고 실제 스택을 옮기지 않는다. 클릭과 동일한 ID 추가 경로를 사용한다.

검증 예시는 철 검과 다이아몬드 검을 함께 추가하고 철 검을 중복 선택한 뒤 저장하는 것이다. 다시 열었을 때 아이콘 두 개와 연결 파일 두 개가 일치해야 한다. 철 검만 해제해도 다이아몬드 검과 프리셋 본문은 그대로 남아야 한다.

검증 시 같은 다이아몬드 검 두 개에 공통 기본값 A를 두고 한쪽에만 B를 지정한다. 기본값을 C로 변경하고 다시 로드한 뒤 C와 B인지 확인한다. B를 해제하면 둘 다 C여야 한다. 존재하지 않는 ID를 외부에서 지정하면 C로 돌아가며 편집기에 경고가 표시되어야 한다.

## 먼저 검증할 동작

1. 원본을 복사한 테스트 월드에서 팩 활성화를 확인한다. 기존 pack_format은 15다. 새 1.21.1 데이터팩에는 48을 쓴다. 아래 명령으로 기존 프리셋이 적용되는지 일반 검과 비교한다.

   ```mcfunction
   /give @s minecraft:diamond_sword[bettercombat:preset_id="bettercombatlibrary:1h_sword"]
   ```

2. 화면을 만들기 전에 테스트 명령 하나로 전용 검의 첫 공격을 바꾼다. 서버에서 완전한 프리셋을 검증한다. 임시 ID로 WeaponRegistry.containers에 넣고 테스트 검에만 preset_id를 붙인다. 공개 메서드 register()는 registrations만 수정하므로 이 경로에는 부족하다. 필요한 경우 맵 접근을 Mixin 접근자 한 곳에 한정한다. 싱글플레이에서는 양쪽이 정적 맵을 공유할 수 있다. 읽기 중인 맵을 직접 수정하지 않고 새 맵으로 교체하는 방식을 검증한다.
3. 공격이 끝난 뒤 새 버전을 적용한다. 첫 공격의 애니메이션과 피해 배율을 각각 바꾼다. 같은 대상과 충전 상태에서 표시 동작과 서버 피해를 확인한다. 기존 검, 쌍수 조건, 취소 후 복원, 월드 재접속도 검사한다. 테스트 검과 임시 ID가 저장되거나 다른 월드에 남지 않아야 한다.
4. 조회 결과가 바뀌어도 실제 공격이 그대로라면 양쪽의 공격 선택 시점과 캐시를 추적한다. 이 검증이 끝나기 전에는 전체 편집 화면이나 멀티플레이 동기화를 만들지 않는다.

## 리로드 제약

설치본의 FabricMod는 SERVER_STARTING에서 BetterCombatMod.loadWeaponAttributes를 호출한다. 이 메서드는 속성을 읽고 설정에 따라 fallback을 처리한 뒤 레지스트리를 인코딩한다. FabricServerNetwork는 접속 설정 단계에서 데이터를 전송한다. 일반 /reload만으로 이 과정이 반복되지 않는다. 월드 재입장은 서버 시작 경로를 다시 타는지 확인할 비교 실험이다.

전체 로더 재호출은 제거된 등록값과 이미 접속한 클라이언트의 동기화 문제를 따로 해결해야 한다. WeaponRegistry.getAttributes(ItemStack)는 preset_id가 가리키는 컨테이너의 attributes()를 먼저 반환한다. 테스트에는 부모 속성을 병합한 완전한 값을 사용한다. 원본 JSON의 parent는 저장할 때 유지한다.

## 편집 흐름

- 라이브러리에서 프리셋을 만들거나 선택한다. 출처가 모드 JAR이거나 fallback이면 새 프리셋으로 복사한다.
- 왼쪽에는 공격 순서와 조건을 표시한다. 복제, 삭제, 드래그 이동을 지원한다. 오른쪽에는 선택한 공격의 애니메이션, 판정, 각도, 피해 배율, upswing, 소리를 표시한다. 무기 공통 자세와 사거리는 별도로 둔다.
- 한손과 쌍수 상태별로 실행 가능한 공격을 강조한다. 조건 판정은 가능한 한 Better Combat의 로직을 재사용한다. 화면을 닫고 바로 시험한 뒤 같은 단계로 돌아온다.
- 테스트와 저장을 분리한다. 취소하면 마지막 테스트를 해제한다. 테스트용 ID는 연결 파일에 저장하지 않는다.
- 원본 JSON에서 수정한 필드만 바꾼다. Extension의 two_handed_pose, attack_range_multiplier, stamina_cost_multiplier, movement_speed_multiplier, attack_speed_multiplier, damage_type과 알 수 없는 키를 보존한다. 기존 config.json은 추천값으로 활용한다.

## 내보내기 검증

별도 팩에 data/bettercombatlibrary/weapon_attributes/1h_sword.json을 저장한다. 다이아몬드 검 전체에 연결하는 경우에만 data/minecraft/weapon_attributes/diamond_sword.json에 아래 내용을 쓴다.

```json
{"parent": "bettercombatlibrary:1h_sword"}
```

기존 팩과 동일한 경로를 쓰면 우선순위를 확인한다. 편집기를 뺀 새 테스트 월드에서 연결과 공격 순서를 확인한다. 기존 11개 프리셋의 무수정 왕복 저장은 JSON 값이 같아야 한다. 새 애니메이션 파일과 소리는 별도 리소스팩으로 관리한다. 첫 버전은 이미 로드된 리소스만 선택한다.
